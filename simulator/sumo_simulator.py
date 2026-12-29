#!/usr/bin/env python3
"""Pretends to be a Parrot Jumping Sumo so the app can be tried without the robot.

    python3 sumo_simulator.py [--loss 0.05] [--log commands.jsonl] [--ball still|circle|away|hide]

Needs Pillow for the camera picture. Point a debug build of the app at this machine:
    adb shell am start -n app.sumopilot/.MainActivity --es host 10.0.2.2
"""
import argparse, io, json, math, random, socket, struct, threading, time
from PIL import Image, ImageDraw

POSTURES = ["standing", "jumper", "kicker"]
JUMPS = ["long", "high"]
TRICKS = ["stop", "spin", "tap", "slowshake", "metronome", "ondulation",
          "spinjump", "spintoposture", "spiral", "slalom"]
FRAGMENT = 1000


class Robot:
    def __init__(self, args):
        self.args = args
        self.log = open(args.log, "w", buffering=1) if args.log else None
        self.udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.udp.bind((args.bind, 54321))
        self.lock = threading.Lock()
        self.band, self.away, self.have = 0, 0, (-1, 0)
        self.start_session(None)

    def start_session(self, peer):
        self.peer, self.seq, self.last_ack_seq = peer, {}, None
        self.pending = {}
        self.speed = self.turn = 0
        self.plans, self.plan, self.plan_ends, self.eyes = {}, None, 0, [255, 255, False, False]
        self.x = self.y = self.heading = 0.0
        self.begin, self.delayed = time.time(), []
        self.posture, self.loaded = 0, False
        self.battery, self.video, self.last = self.args.battery, False, "-"
        self.video_acked = self.video_sent = self.pongs = 0
        self.last_rx = time.time()

    def note(self, what, **data):
        self.last = what + (" " + " ".join(map(str, data.values())) if data else "")
        print(what, data or "", flush=True)
        if self.log:
            self.log.write(json.dumps({"t": time.time(), "cmd": what, **data}) + "\n")

    # --- sending -------------------------------------------------------------
    def raw(self, data):
        if self.peer and random.random() >= self.args.loss:
            try:
                self.udp.sendto(data, self.peer)
            except OSError:
                pass

    def send(self, kind, buf, payload):
        with self.lock:
            seq = self.seq[buf] = (self.seq.get(buf, 0) + 1) % 256
        data = struct.pack("<BBBI", kind, buf, seq, 7 + len(payload)) + payload
        if kind == 4:
            self.pending[seq] = [data, time.time(), 0]
        self.raw(data)

    def event(self, project, cls, cmd, args=b""):
        self.send(4, 126, struct.pack("<BBH", project, cls, cmd) + args)

    # --- receiving -----------------------------------------------------------
    def receive(self):
        while True:
            data, addr = self.udp.recvfrom(65535)
            if not self.peer or random.random() < self.args.loss:
                continue
            self.peer = addr  # also works behind the emulator's NAT
            self.last_rx = time.time()
            kind, buf, seq, size = struct.unpack_from("<BBBI", data)
            if size != len(data):
                self.note("BAD_SIZE", size=size, real=len(data))
                continue
            body = data[7:]
            if kind == 1 and buf == 126 + 128:
                self.pending.pop(body[0], None)
            elif buf == 0:
                self.send(2, 1, body)
            elif buf == 1:
                self.pongs += 1
            elif buf == 13:
                number, high, low = struct.unpack("<HQQ", body)
                self.video_acked += 1
                self.have = number, high << 64 | low
            elif buf in (10, 11):
                if kind == 4:
                    self.raw(struct.pack("<BBBIB", 1, buf + 128, seq, 8, seq))
                    if seq == self.last_ack_seq:
                        continue
                    self.last_ack_seq = seq
                self.command(body)

    def command(self, body):
        project, cls, cmd = struct.unpack_from("<BBH", body)
        a, key = body[4:], (project, cls, cmd)
        if self.plan and project == 3 and cls in (0, 2) and key != (3, 2, 4):
            if key != (3, 0, 0) or a[0]:
                self.note("IGNORED_WHILE_PLAN", key=key)
            return
        if key == (3, 0, 0):
            flag, speed, turn = struct.unpack("<Bbb", a)
            if not flag:
                speed = turn = 0
            if (speed, turn) != (self.speed, self.turn):
                self.speed, self.turn = speed, turn
                if self.log:
                    self.log.write(json.dumps({"t": time.time(), "cmd": "move",
                                               "speed": speed, "turn": turn}) + "\n")
        elif key == (3, 0, 1):
            p, = struct.unpack("<I", a)
            self.posture = p
            self.note("posture", to=POSTURES[p])
            self.event(3, 1, 0, struct.pack("<i", p))
        elif key == (3, 0, 2):
            angle, = struct.unpack("<f", a)
            self.heading += angle
            self.to_turn = angle
            self.note("turn_by", deg=round(math.degrees(angle)))
        elif key == (3, 2, 0):
            self.note("jump_stop")
        elif key == (3, 2, 3):
            kind, = struct.unpack("<I", a)
            if self.battery < 15 or self.posture not in ((1, 2) if kind == 0 else (1,)):
                self.note("jump_refused", kind=JUMPS[kind])
            elif self.posture == 2 and not self.loaded:
                self.note("kick_loading")
                self.load(True)
            else:
                self.note("jump", kind=JUMPS[kind])
                self.load(False)
        elif key in ((3, 2, 1), (3, 2, 2)):
            self.note("jump_load" if cmd == 2 else "jump_cancel")
            self.load(cmd == 2 and self.battery >= 15)
        elif key == (3, 2, 4) and self.plan:
            if a == bytes(4):
                self.end_plan("plan_stopped")
        elif key == (3, 14, 1):
            uuid = a.split(b"\0")[0].decode()
            try:
                with open(f"{self.args.files}/internal_000/Jumping_Sumo/scripts/{uuid}.json") as f:
                    plan = json.load(f)
                assert plan["uuid"] == uuid and plan["product"] and type(plan["version"]) is int
                assert all(type(i["duration"]) is float for i in plan["instructions"] if i["name"] == "wait")
                self.plans[uuid] = plan
                self.event(3, 15, 2, struct.pack("<i", 0))
            except (OSError, ValueError, KeyError, AssertionError) as e:
                self.note("BAD_PLAN", error=repr(e))
                self.event(3, 15, 2, struct.pack("<i", 1 if isinstance(e, OSError) else 2))
        elif key == (3, 14, 3):
            uuid = a.split(b"\0")[0].decode()
            if uuid not in self.plans:
                self.event(3, 15, 4, struct.pack("<i", 2))
            elif not self.plan:
                self.plan, self.plan_ends = self.play(self.plans[uuid]["instructions"]), time.time()
                self.event(3, 15, 4, struct.pack("<i", 0))
                self.note("plan", name=self.plans[uuid]["name"])
        elif key == (3, 2, 4):
            self.note("trick", name=TRICKS[struct.unpack("<I", a)[0]])
        elif key == (3, 8, 0):
            kind, self.band, channel = struct.unpack("<IIB", a)
            self.note("wifi_band", band=self.band)
            self.away = time.time() + 6  # the Wi-Fi vanishes and comes back
            self.start_session(None)
        elif key == (3, 12, 0):
            self.note("volume", percent=a[0])
        elif key == (3, 12, 1):
            self.note("voice", name=["default", "robot", "insect", "monster"][struct.unpack("<I", a)[0]])
        elif key == (3, 18, 0):
            self.video = bool(a[0])
            self.note("video", on=self.video)
        elif key in ((0, 4, 1), (0, 4, 2)):
            self.note("date" if cmd == 1 else "time", value=a.rstrip(b"\0").decode())
        elif key == (0, 2, 0):
            self.note("all_settings")
            self.event(3, 9, 0, struct.pack("<iiB", self.band + 1, self.band, 40 if self.band else 6))
        elif key == (0, 4, 0):
            self.note("all_states")
            self.event(0, 5, 1, bytes([self.battery]))
            self.event(3, 1, 0, struct.pack("<i", self.posture))
            self.event(3, 1, 1, struct.pack("<i", 2 if self.battery < 15 else 0))
            self.load(self.loaded)
            self.event(3, 11, 4, bytes([5]))
        else:
            self.note("UNKNOWN", key=key)

    def play(self, instructions):
        """Yields how long to wait."""
        for i in instructions:
            sides = {"both": (0, 1), "left": (0,), "right": (1,)}[i["side"]] if "side" in i else ()
            for side in sides:
                self.eyes[side + 2 * (i["name"] == "ledRed")] = i["value"] if i["name"] == "ledGreen" else i["lit"]
            if i["name"] == "wait":
                if self.log:
                    self.log.write(json.dumps({"t": time.time(), "cmd": "eyes", "show": self.eyes}) + "\n")
                yield i["duration"]

    def end_plan(self, why):
        self.plan, self.eyes = None, [255, 255, False, False]
        self.event(3, 15, 4, struct.pack("<i", 1))
        self.note(why)

    def load(self, loaded):
        self.loaded = loaded
        self.event(3, 3, 0, struct.pack("<i", (5 if loaded else 4) if self.battery < 15 else (2 if loaded else 1)))

    # --- periodic work -------------------------------------------------------
    def tick(self):
        number, n = 0, 0
        while True:
            time.sleep(1 / 15)
            n += 1
            if not self.peer:
                continue
            if time.time() - self.last_rx > 3:
                self.note("client_gone", pongs=self.pongs, video_acks=self.video_acked,
                          fragments=self.video_sent, moving=bool(self.speed or self.turn))
                self.start_session(None)
                continue
            while self.plan and time.time() >= self.plan_ends:
                try:
                    self.plan_ends += next(self.plan) / self.args.hurry
                except StopIteration:
                    self.end_plan("plan_over")
            self.heading += self.turn / 100 * 0.25 * self.args.turn_rate
            self.x += math.sin(self.heading) * self.speed / 100 * 0.3
            self.y += math.cos(self.heading) * self.speed / 100 * 0.3
            if n % 15 == 0:
                t = time.time()
                self.send(2, 0, struct.pack("<II", int(t), int(t % 1 * 1e9)))
            for seq, item in list(self.pending.items()):
                if time.time() - item[1] > 0.15:
                    item[1], item[2] = time.time(), item[2] + 1
                    self.raw(item[0])
                    if item[2] > 5:
                        self.pending.pop(seq, None)
            if self.video and n % max(1, round(15 / self.args.fps)) == 0:
                number = (number + 1) & 0xffff
                late = self.args.lights_out and time.time() - self.begin > self.args.lights_out
                if self.args.flat:
                    jpeg = self.flat()
                    if late:
                        out = io.BytesIO()
                        Image.open(io.BytesIO(jpeg)).point(lambda v: v // 20).save(out, "JPEG")
                        jpeg = out.getvalue()
                else:
                    jpeg = self.camera()
                if not (self.args.video_ends and time.time() - self.begin > self.args.video_ends):
                    self.delayed.append((time.time() + self.args.delay, number, jpeg))
            while self.delayed and self.delayed[0][0] <= time.time():
                self.send_image(*self.delayed.pop(0)[1:])
            if self.args.ball and self.log and n % 3 == 0 and self.ball():
                bx, by = self.ball()
                self.log.write(json.dumps({"t": time.time(), "cmd": "ball", "speed": self.speed, "turn": self.turn,
                                           "distance": round(math.hypot(bx - self.x, by - self.y), 2)}) + "\n")

    def send_image(self, number, jpeg):
        parts = [jpeg[i:i + FRAGMENT] for i in range(0, len(jpeg), FRAGMENT)]

        def work():
            for _ in range(4):  # like the robot: repeat what has not been acknowledged until the next picture
                for i, part in enumerate(parts):
                    if self.have[0] != number or not self.have[1] >> i & 1:
                        self.video_sent += 1
                        self.send(3, 125, struct.pack("<HBBB", number, 0, i, len(parts)) + part)
                time.sleep(.014)
        threading.Thread(target=work, daemon=True).start()

    def ball(self):
        """Where the ball lies on the floor. It starts to move once the robot does."""
        if not (self.x or self.y or self.heading):
            self.begin = time.time()
        t = time.time() - self.begin
        if self.args.ball == "hide" and t > 3:
            return None
        if self.args.ball == "circle":
            return 1.8 * math.sin(t * .35), 4 - 1.8 * math.cos(t * .35) + 1.5
        if self.args.ball == "away":
            return .8 + min(t, 8) * .3, 3 + min(t, 8) * .6
        return .9, 3.5

    def draw_ball(self, img, view, screen):
        side, depth = view(*self.ball())
        if depth < .25:
            return
        x, floor = screen(side, depth)
        r = .15 * 420 / depth
        d, y = ImageDraw.Draw(img), floor - r
        d.ellipse((x - r, floor - r * .25, x + r, floor + r * .25), fill=(70, 52, 38))
        for i in range(12):  # dark at the bottom, a reflection at the top
            k, light = 1 - i / 12, .5 + i / 12 * .6
            cx, cy = x + r * .3 * (1 - k), y - r * .35 * (1 - k)
            d.ellipse((cx - r * k, cy - r * k, cx + r * k, cy + r * k), fill=tuple(int(min(255, c * light)) for c in (190, 215, 50)))
        d.ellipse((x + r * .2, y - r * .5, x + r * .4, y - r * .3), fill=(250, 250, 240))

    def flat(self):
        """The view in the flat of flat.py, which also moves the robot."""
        if not hasattr(self, "world"):
            s = socket.socket(socket.AF_UNIX)
            s.connect(self.args.flat)
            self.world, self.world_time = s.makefile("rwb"), time.time()
        now = time.time()
        most = 2 * (now - self.world_time)  # radians; few pictures arrive here, so slowly
        step = max(-most, min(most, getattr(self, "to_turn", 0)))
        self.to_turn = getattr(self, "to_turn", 0) - step
        self.world.write(f"{self.speed} {self.turn} {now - self.world_time:.3f} {step:.4f}\n".encode())
        self.world.flush()
        self.world_time = now
        x, y, _, hits, _, length, size = self.world.readline().split()
        jpeg = self.world.read(int(size))
        if self.log:
            self.log.write(json.dumps({"t": now, "cmd": "flat", "x": float(x), "y": float(y), "hits": int(hits), "length": float(length)}) + "\n")
        return jpeg

    def camera(self):
        """A tiled floor seen from the robot, plus a few pillars to steer around."""
        img = Image.new("RGB", (640, 480), (150, 172, 186))
        d = ImageDraw.Draw(img)
        d.rectangle((0, 230, 640, 480), fill=(122, 92, 66))
        s, c = math.sin(self.heading), math.cos(self.heading)

        def view(px, py):
            dx, dy = px - self.x, py - self.y
            return dx * c - dy * s, dx * s + dy * c

        def screen(side, depth):
            return 320 + side / depth * 420, 230 + 200 / depth

        gx, gy = round(self.x), round(self.y)
        for i in range(-10, 11):
            for a, b in (((gx + i, gy - 10), (gx + i, gy + 10)), ((gx - 10, gy + i), (gx + 10, gy + i))):
                (s1, d1), (s2, d2) = view(*a), view(*b)
                if d1 < .4 and d2 < .4:
                    continue
                if d1 < .4:
                    s1, d1 = s1 + (s2 - s1) * (.4 - d1) / (d2 - d1), .4
                if d2 < .4:
                    s2, d2 = s2 + (s1 - s2) * (.4 - d2) / (d1 - d2), .4
                d.line((*screen(s1, d1), *screen(s2, d2)), fill=(92, 66, 46), width=2)
        pillars = [(-2, 4, (196, 84, 62)), (2, 6, (72, 128, 160)), (0, 10, (210, 170, 70)),
                   (-4, -3, (110, 150, 90)), (4, -5, (150, 100, 160))]
        for px, py, color in sorted(pillars, key=lambda p: -view(p[0], p[1])[1]):
            side, depth = view(px, py)
            if depth > .5:
                x, y = screen(side, depth)
                w = 130 / depth
                d.rectangle((x - w / 2, y - 420 / depth, x + w / 2, y), fill=color)
        if self.args.ball:
            if self.ball():
                self.draw_ball(img, view, screen)
            noise = Image.effect_noise(img.size, 50).convert("L")
            img = Image.blend(img, Image.merge("RGB", (noise, noise.rotate(180), noise.transpose(Image.Transpose.FLIP_TOP_BOTTOM))), .2)
            d = ImageDraw.Draw(img)
        for x, side in ((250, 0), (340, 1)) if self.args.files else ():
            green, red = self.eyes[side], self.eyes[side + 2]
            d.ellipse((x, 400, x + 30, 430), fill=(230 if red else 0, green, 0), outline="black")
        d.text((250, 440), f"SIMULATOR  {self.last}", fill="white")
        out = io.BytesIO()
        img.save(out, "JPEG", quality=70)
        return out.getvalue()

    def discovery(self):
        server = socket.socket()
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        server.bind((self.args.bind, 44444))
        server.listen()
        print("Simulated Jumping Sumo is waiting for the app ...", flush=True)
        while True:
            conn, addr = server.accept()
            with conn:
                if time.time() < self.away:
                    continue
                conn.settimeout(5)
                try:
                    hello = json.loads(conn.recv(4096).rstrip(b"\0"))
                    self.start_session((addr[0], int(hello["d2c_port"])))
                    conn.sendall(json.dumps({
                        "status": 0, "c2d_port": 54321, "arstream_fragment_size": FRAGMENT,
                        "arstream_fragment_maximum_number": 128,
                        "c2d_update_port": 51, "c2d_user_port": 21}).encode() + b"\0")
                    self.note("connected", name=hello["controller_name"])
                except (OSError, ValueError, KeyError) as e:
                    print("bad discovery:", e, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--loss", type=float, default=0, help="share of UDP packets to drop, 0..1")
    p.add_argument("--battery", type=int, default=87, help="reported charge; below 15 it refuses to jump")
    p.add_argument("--fps", type=float, default=15, help="camera pictures per second, up to 15")
    p.add_argument("--ball", choices=["still", "circle", "away", "hide"], help="put a tennis ball on the floor")
    p.add_argument("--flat", help="socket file of flat.py, whose furnished flat the robot then drives through")
    p.add_argument("--lights-out", type=float, default=0, help="seconds until it gets dark")
    p.add_argument("--video-ends", type=float, default=0, help="seconds until no more pictures come")
    p.add_argument("--delay", type=float, default=0, help="seconds until a camera picture is sent")
    p.add_argument("--files", help="the robot's storage, data/ftp in the folder of fake_robot_shell.py")
    p.add_argument("--hurry", type=float, default=1, help="how much faster light programs run")
    p.add_argument("--turn-rate", type=float, default=1, help="how strongly the robot turns")
    p.add_argument("--bind", default="127.0.0.1", help="address to listen on (0.0.0.0 for a real phone)")
    p.add_argument("--log", help="write received commands to this file")
    robot = Robot(p.parse_args())
    for job in (robot.receive, robot.tick):
        threading.Thread(target=job, daemon=True).start()
    robot.discovery()
