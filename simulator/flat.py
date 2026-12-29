"""A furnished flat for sumo_simulator.py --flat, drawn by Blender:
    blender -b --factory-startup -P flat.py -- [socket file]
For each line "speed turn seconds" it answers "x y heading hits touching length bytes" and a JPEG picture."""
import bpy, math, os, random, socket, sys, tempfile
import numpy as np

address = sys.argv[-1]
bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene
RECTS = [(4.2, 1.5, 4.4, 1.7)]  # what the robot can bump into, seen from above


def mat(name, c):
    m = bpy.data.materials.new(name)
    m.diffuse_color = (*c, 1)
    return m


def box(x0, y0, z0, x1, y1, z1, m):
    if z0 < .15 and z1 > .03:
        RECTS.append((x0, y0, x1, y1))
    bpy.ops.mesh.primitive_cube_add(size=1, location=((x0+x1)/2, (y0+y1)/2, (z0+z1)/2))
    o = bpy.context.object
    o.scale = (x1-x0, y1-y0, z1-z0)
    o.data.materials.append(m)


wood, wall, white = mat("wood", (.42,.25,.12)), mat("wall", (.75,.72,.66)), mat("white", (.85,.85,.85))
blue, dark, oak = mat("sofa", (.12,.2,.35)), mat("dark", (.08,.06,.05)), mat("oak", (.5,.33,.18))
red, rug = mat("red", (.6,.08,.06)), mat("rug", (.45,.42,.38))
W, H = 6, 5
box(-.1,-.1,-.1,W+.1,H+.1,0,wood)
for a in ((-.1,-.1,W+.1,0),(-.1,H,W+.1,H+.1),(-.1,0,0,H),(W,0,W+.1,H)): box(a[0],a[1],0,a[2],a[3],2.5,wall)
box(0,0,2.5,W,H,2.6,white)
for a in ((0,0,W,.02),(0,H-.02,W,H),(0,0,.02,H),(W-.02,0,W,H)): box(a[0],a[1],0,a[2],a[3],.08,white)
box(.1,1.2,.0,1.0,3.4,.42,blue); box(.1,1.2,.42,.35,3.4,.85,blue)
for x,y in ((2.6,3.2),(3.9,3.2),(2.6,4.1),(3.9,4.1)): box(x,y,0,x+.06,y+.06,.7,oak)
box(2.5,3.1,.7,4.05,4.25,.74,oak)
for x,y in ((3.0,2.6),(3.4,2.6),(3.0,2.95),(3.4,2.95)): box(x,y,0,x+.03,y+.03,.45,dark)
box(2.98,2.58,.45,3.45,3.0,.48,dark)
box(5.3,.6,0,5.95,2.2,1.9,white); box(2.2,.9,0,2.6,1.25,.35,red); box(1.6,1.6,0,3.2,2.3,.01,rug)
bpy.ops.mesh.primitive_uv_sphere_add(radius=.12, location=(4.3,1.6,.12)); bpy.context.object.data.materials.append(red)
box(4.6,3.6,0,4.75,3.9,.12,dark)

# floor boards
im = bpy.data.images.new("planks", 512, 512); a = np.ones((512,512,4), "f"); rng = np.random.default_rng(1)
for r in range(16):
    off = rng.integers(0,512); 
    for k in range(2):
        c = np.array((.55,.36,.2))*rng.uniform(.8,1.15); x0 = (off+k*256)%512; idx = np.arange(x0,x0+256)%512
        a[r*32:r*32+32, idx, :3] = c*(1+.06*np.sin(np.arange(256)[None,:,None]/9+rng.uniform(0,9))+rng.normal(0,.03,(32,1,1))); a[r*32:r*32+32, x0, :3] = .15
    a[r*32, :, :3] = .15
im.pixels = a.ravel()
bpy.ops.mesh.primitive_plane_add(size=1, location=(3,2.5,.001)); fl = bpy.context.object; fl.scale = (6,5,1)
m = bpy.data.materials.new("fl"); m.use_nodes = True; t = m.node_tree.nodes.new("ShaderNodeTexImage"); t.image = im
b = next(n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED"); m.node_tree.links.new(t.outputs[0], b.inputs["Base Color"]); m.node_tree.nodes.active = t; fl.data.materials.append(m)
for l in fl.data.uv_layers.active.data: l.uv = (l.uv[0]*2.5, l.uv[1]*2.1)

# pictures on the walls and books in the shelf, by which the robot can tell where it is
def picture(name, seed, x, y, z, w, h, facing, books=False):
    g = np.random.default_rng(seed); p = np.ones((96, 128, 4), "f"); p[..., :3] = g.uniform(.5, .95, 3)
    if books:
        for row in range(3):
            x0 = 2
            while x0 < 124:
                n = int(g.integers(4, 11)); top = int(g.integers(20, 29)); p[row*32+2:row*32+top, x0:x0+n-1, :3] = g.uniform(.05, .9, 3); x0 += n
            p[row*32:row*32+2, :, :3] = .2
    else:
        for _ in range(9):
            a, b = g.integers(0, 110), g.integers(0, 80); p[b:b+int(g.integers(6, 40)), a:a+int(g.integers(6, 50)), :3] = g.uniform(0, 1, 3)
        p[:3, :, :3] = p[-3:, :, :3] = p[:, :3, :3] = p[:, -3:, :3] = .08
    im = bpy.data.images.new(name, 128, 96); im.pixels = p.ravel()
    bpy.ops.mesh.primitive_plane_add(size=1, location=(x, y, z)); o = bpy.context.object
    o.scale = (w, h, 1); o.rotation_euler = (math.radians(90), 0, math.radians(facing))
    m = bpy.data.materials.new(name); m.use_nodes = True; t = m.node_tree.nodes.new("ShaderNodeTexImage"); t.image = im
    b = next(n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED"); m.node_tree.links.new(t.outputs[0], b.inputs["Base Color"])
    m.node_tree.nodes.active = t; o.data.materials.append(m)


if not os.environ.get("BARE"):
    picture("p1", 1, 1.2, .005, 1.2, .9, .7, 180); picture("p2", 2, 3.9, .005, .9, .5, .7, 180)
    picture("p3", 3, 1.5, H-.005, 1.0, .8, .6, 0); picture("p4", 4, 5.0, H-.005, 1.1, 1.0, .7, 0)
    picture("p5", 5, .005, 4.3, .9, .7, .6, 90); picture("p6", 6, W-.005, 3.4, 1.0, .9, .7, -90)
    picture("b1", 7, 5.29, 1.4, .95, 1.5, 1.8, -90, True)

cam = bpy.data.cameras.new("c"); cam.angle = math.radians(99.7); cam.clip_start = .02
co = bpy.data.objects.new("c", cam); sc.collection.objects.link(co); sc.camera = co
sc.render.engine = "BLENDER_WORKBENCH"
sh = sc.display.shading
sh.light, sh.color_type, sh.show_shadows, sh.shadow_intensity, sh.show_cavity = "STUDIO", "TEXTURE", True, .35, True
sc.view_settings.view_transform = "Standard"
sc.render.resolution_x, sc.render.resolution_y = 640, 480
sc.render.image_settings.file_format = "JPEG"
x, y, h = 1.4, .6, math.radians(60)
if os.environ.get("START"):
    x, y, h = map(float, os.environ["START"].split()); h = math.radians(h)
# How far the robot nods when it speeds up or brakes, and shakes while driving, in degrees
nod, shakes, wobble = 0, random.Random(5), float(os.environ.get("WOBBLE", 0))
rate = 1
R, hits, touching, length, v, w = .1, 0, False, 0, 0, 0
def blocked(px, py): return any((px-min(max(px,a),c))**2+(py-min(max(py,b),d))**2 < R*R for a,b,c,d in RECTS)

s = socket.socket(socket.AF_UNIX)
s.bind(address)
s.listen(1)
c, _ = s.accept()
f = c.makefile("rwb")
path = os.path.join(tempfile.mkdtemp(), "view.jpg")
for line in f:
    sp, tu, dt, by = map(float, line.split())
    h -= by
    for _ in range(max(1, round(dt/.02))):
        nod += ((sp/100*2-v)*4*wobble + shakes.gauss(0, 1)*min(1, abs(v)*3)*wobble - nod)*.25; v += (sp/100*2-v)*.12; w += (-tu/100*5*rate-w)*.15; h += w*.02; nx, ny = x+math.cos(h)*v*.02, y+math.sin(h)*v*.02
        if blocked(nx, ny):
            if not touching: hits += 1
            touching = True; v *= .5
        else:
            length += abs(v)*.02; x, y = nx, ny
            if not blocked(x+math.cos(h)*.03, y+math.sin(h)*.03): touching = False
    co.location = (x+math.cos(h)*.05, y+math.sin(h)*.05, .11); co.rotation_euler = (math.radians(90 + 3.75 + nod),0,h-math.pi/2)
    sc.render.filepath = path; bpy.ops.render.render(write_still=True); d = open(path,"rb").read()
    f.write(f"{x:.3f} {y:.3f} {h:.3f} {hits} {int(touching)} {length:.2f} {len(d)}\n".encode()+d); f.flush()
