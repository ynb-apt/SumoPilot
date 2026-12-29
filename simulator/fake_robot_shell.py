#!/usr/bin/env python3
"""Telnet server with a busybox shell in a sandbox, to test joining the home Wi-Fi.

    python3 fake_robot_shell.py [--mode ok|no-network|wrong-password|unsupported|hang] [--port 2323]

With --ftp PORT also the robot's file storage, /data/ftp, so that lights and own sounds can be tried.
Needs busybox and bwrap. bcmwl, ifconfig, udhcpc, ps, kill and reboot are stand-ins that only
write what they were asked to do to /data/calls.log inside the sandbox (--dir on this machine).
"""
import argparse, os, pty, select, shutil, socket, subprocess, tempfile, threading

FAKES = {
    "bcmwl": '''echo "bcmwl $*" >> /data/calls.log
case "$1" in
bssid) [ "$MODE" = no-network ] && { echo "bcmwl: Not Associated"; exit 1; }; echo 02:00:00:00:00:01;;
join) [ "$MODE" = hang ] && exec sleep 999;;
status) echo "SSID: ...";;
esac''',
    "ifconfig": 'echo "ifconfig $*" >> /data/calls.log; [ "$1" != eth0 ]',
    "udhcpc": '''echo "udhcpc $*" >> /data/calls.log
[ "$MODE" = wrong-password ] && { echo "No lease, failing"; exit 1; }
interface=$2 $4 deconfig; interface=$2 ip=10.0.0.55 subnet=255.255.255.0 $4 bound''',
    "ps": 'echo "  321 root 1234 S udhcpd /etc/udhcpd.conf.wifi_bcm"; echo "  400 root 1 S dragon-prog"',
    "reboot": 'echo "reboot $*" >> /data/calls.log',
}


def build(root, mode):
    os.makedirs(f"{root}/bin"), os.makedirs(f"{root}/data", exist_ok=True)
    shutil.copy(shutil.which("busybox"), f"{root}/bin/busybox")
    for name in "sh ash cat echo printf sleep wc grep awk chmod which sync true touch rm tail mv ln readlink ls [".split():
        os.symlink("busybox", f"{root}/bin/{name}")
    fakes = dict(FAKES)
    if mode == "hang":  # shortens the robot's 70 seconds of patience
        os.remove(f"{root}/bin/sleep")
        fakes["sleep"] = '[ "$1" = 70 ] && set -- 8; exec busybox sleep "$1"'
    for name, body in fakes.items():
        if name == "bcmwl" and mode == "unsupported":
            continue
        with open(f"{root}/bin/{name}", "w") as f:
            f.write("#!/bin/sh\n" + body + "\n")
        os.chmod(f"{root}/bin/{name}", 0o755)


VOICES = {"robot": "posture jump load fail spin lowbattery", "insect": "posture jump load fall spin lowbattery",
          "monster": "posture jump load fall spin lowbattery"}


def sounds(root):
    for voice, names in VOICES.items():
        os.makedirs(f"{root}/audio/{voice}")
        for name in names.split():
            with open(f"{root}/audio/{voice}/{name}.wav", "w") as f:
                f.write(f"original {voice} {name}")
    os.symlink("fail.wav", f"{root}/audio/robot/fall.wav")  # like on the robot


def ftp(conn, top):
    """As much of an FTP server as busybox ftpd offers."""
    lines, passive = conn.makefile("r", newline="\r\n"), None

    def say(text):
        conn.sendall((text + "\r\n").encode())

    say("220 Operation successful")
    for line in lines:
        verb, _, arg = line.strip().partition(" ")
        path = os.path.normpath(f"{top}/{arg}")
        if not path.startswith(top):
            say("550 Error")
        elif verb == "USER":
            say("230 Operation successful")
        elif verb == "TYPE":
            say("200 Operation successful")
        elif verb == "MKD":
            try:
                os.mkdir(path)
                say(f'257 "{arg}"')
            except OSError:
                say("550 Error")
        elif verb == "PASV":
            passive = socket.create_server((conn.getsockname()[0], 0))
            port = passive.getsockname()[1]
            say(f"227 PASV ok ({conn.getsockname()[0].replace('.', ',')},{port // 256},{port % 256})")
        elif verb == "STOR":
            try:
                with open(path, "wb") as f:
                    say("150 Ok to send data")
                    data, _ = passive.accept()
                    shutil.copyfileobj(data.makefile("rb"), f)
                    data.close()
                say("226 Operation successful")
                print("stored", arg, flush=True)
            except OSError:
                say("553 Error")
        elif verb == "SIZE" and os.path.isfile(path):
            say(f"213 {os.path.getsize(path)}")
        else:
            say("550 Error")
    conn.close()


def serve_ftp(bind, port, top):
    os.makedirs(f"{top}/internal_000/Jumping_Sumo", exist_ok=True)
    server = socket.create_server((bind, port))
    while True:
        threading.Thread(target=ftp, args=(server.accept()[0], top), daemon=True).start()


def serve(conn, root, mode):
    master, slave = pty.openpty()
    env = {"PATH": "/bin", "MODE": mode, "PS1": "[JS] $ ", "TERM": "vt102"}
    libs = [a for d in ("/lib", "/lib64", "/usr/lib") if os.path.exists(d) for a in ("--ro-bind", d, d)]
    shell = subprocess.Popen(
        ["bwrap", "--unshare-all", "--ro-bind", f"{root}/bin", "/bin", *libs, "--bind", f"{root}/data", "/data",
         "--bind", f"{root}/audio", "/media/audio", "--tmpfs", "/tmp", "--dev", "/dev", "--clearenv", *[x for k, v in env.items() for x in ("--setenv", k, v)],
         "/bin/sh", "-i"], stdin=slave, stdout=slave, stderr=slave, start_new_session=True)
    os.close(slave)
    conn.sendall(bytes([255, 253, 1, 255, 253, 31, 255, 251, 1, 255, 251, 3]) + b"\r\nBusyBox (fake robot)\r\n")
    open_ = True
    while True:
        ready, _, _ = select.select([master] + ([conn] if open_ else []), [], [], 1)
        if conn in ready:
            data = conn.recv(4096)
            if not data:
                break
            clean, i = bytearray(), 0
            while i < len(data):
                if data[i] == 255:
                    i += 3
                else:
                    clean.append(data[i]); i += 1
            os.write(master, bytes(clean))
        if master in ready:
            try:
                conn.sendall(os.read(master, 4096))
            except OSError:
                break
    conn.close()
    print("telnet closed", flush=True)
    return shell, master  # keeps running: the join script must survive the end of telnet


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--mode", default="ok", choices=["ok", "no-network", "wrong-password", "unsupported", "hang"])
    p.add_argument("--port", type=int, default=2323)
    p.add_argument("--bind", default="127.0.0.1")
    p.add_argument("--ftp", type=int, help="port for the file storage, 21 on the robot")
    p.add_argument("--dir", help="folder for the sandbox, must not exist yet")
    a = p.parse_args()
    root = a.dir or tempfile.mkdtemp(prefix="sumo-")
    build(root, a.mode)
    sounds(root)
    if a.ftp:
        threading.Thread(target=serve_ftp, args=(a.bind, a.ftp, f"{root}/data/ftp"), daemon=True).start()
    print("sandbox in", root, flush=True)
    server = socket.socket()
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind((a.bind, a.port))
    server.listen()
    kept = []
    while True:
        kept.append(serve(server.accept()[0], root, a.mode))
