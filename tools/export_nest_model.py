"""Bake the authored Blockbench nest into a NeoForge OBJ and a Builder preview model."""

import argparse
import base64
import json
import math
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


# Each quad uses top-left, bottom-left, bottom-right, top-right as seen from outside.
QUADS = {
    "north": ((1, 1, 0), (1, 0, 0), (0, 0, 0), (0, 1, 0)),
    "south": ((0, 1, 1), (0, 0, 1), (1, 0, 1), (1, 1, 1)),
    "east": ((1, 1, 1), (1, 0, 1), (1, 0, 0), (1, 1, 0)),
    "west": ((0, 1, 0), (0, 0, 0), (0, 0, 1), (0, 1, 1)),
    "up": ((0, 1, 0), (0, 1, 1), (1, 1, 1), (1, 1, 0)),
    "down": ((0, 0, 1), (0, 0, 0), (1, 0, 0), (1, 0, 1)),
}


def vertex(element, corner):
    xyz = [element["to" if bit else "from"][axis] for axis, bit in enumerate(corner)]
    angle = math.radians(element.get("rotation", [0, 0, 0])[2])
    if angle:
        x, y = (xyz[i] - element["origin"][i] for i in range(2))
        xyz[0] = element["origin"][0] + x * math.cos(angle) - y * math.sin(angle)
        xyz[1] = element["origin"][1] + x * math.sin(angle) + y * math.cos(angle)
    return tuple((value + offset) / 16 for value, offset in zip(xyz, (8, 0, 8)))


def build(source):
    model = json.loads(source.read_text(encoding="utf-8-sig"))
    if any(any(g.get("rotation", [])) for g in model["groups"]):
        raise ValueError("Expected an unrotated Blockbench group hierarchy")
    textures = model["textures"]
    names = [Path(texture["name"]).stem for texture in textures]
    ns = "hd2objectives"
    base = f"assets/{ns}/"
    assets = {f"{base}textures/block/{name}.png": base64.b64decode(texture["source"].split(",", 1)[1])
              for name, texture in zip(names, textures)}
    obj = ["mtllib nest_entrance.mtl"]
    preview_elements = []
    index = 1
    for element in model["elements"]:
        if not element.get("export", True):
            continue
        if (element.get("type") != "cube" or element.get("inflate", 0)
                or any(element.get("rotation", [0, 0, 0])[:2])):
            raise ValueError(f"Unsupported cube transform: {element['name']}")
        preview_faces = {}
        for face, corners in QUADS.items():
            spec = element["faces"].get(face)
            if not spec or spec.get("texture") is None:
                continue
            if spec.get("rotation", 0):
                raise ValueError(f"Unsupported UV rotation: {element['name']}")
            tex = spec["texture"]
            width = textures[tex]["uv_width"]
            height = textures[tex]["uv_height"]
            u0, v0, u1, v1 = spec["uv"]
            uv = ((u0, v0), (u0, v1), (u1, v1), (u1, v0))
            obj.append(f"usemtl {names[tex]}")
            for corner, (u, v) in zip(corners, uv):
                x, y, z = vertex(element, corner)
                obj.append(f"v {x:.7f} {y:.7f} {z:.7f}")
                obj.append(f"vt {u / width:.7f} {1 - v / height:.7f}")
            obj.append("f " + " ".join(f"{i}/{i}" for i in range(index, index + 4)))
            index += 4
            preview_faces[face] = {"uv": [16*u0/width, 16*v0/height, 16*u1/width, 16*v1/height], "texture": f"#{tex}"}
        entry = {k: [min(32, value + offset) for value, offset in zip(element[k], (8, 0, 8))]
                 for k in ("from", "to")}
        if preview_faces and all(a <= b for a, b in zip(entry["from"], entry["to"])):
            preview_elements.append({**entry, "faces": preview_faces})
    mtl = "\n".join(f"newmtl {name}\nKd 1 1 1\nmap_Kd {ns}:block/{name}\n" for name in names)
    assets[f"{base}models/block/nest_entrance.obj"] = ("\n".join(obj) + "\n").encode()
    assets[f"{base}models/block/nest_entrance.mtl"] = mtl.encode()
    block_model = f"{base}models/block/nest_entrance.json"
    assets[block_model] = json_bytes({"loader": "neoforge:obj", "model": f"{ns}:models/block/nest_entrance.obj",
                                     "automatic_culling": False, "flip_v": False,
                                     "textures": {"particle": f"{ns}:block/{names[0]}"}})
    assets[f"{base}blockstates/nest_node.json"] = json_bytes({"variants": {
        f"facing={direction}": {"model": f"{ns}:block/nest_entrance", "y": angle}
        for direction, angle in zip(("north", "east", "south", "west"), (0, 90, 180, 270))}})
    preview = json_bytes({"textures": {str(i): f"{ns}:block/{name}" for i, name in enumerate(names)},
                          "elements": preview_elements})
    return assets, block_model, preview, index // 4


def json_bytes(value):
    return (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode("utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("--preview-pack", type=Path)
    args = parser.parse_args()
    assets, key, preview, face_count = build(args.source)
    root = Path(__file__).resolve().parents[1] / "src/main/resources"
    for relative, data in assets.items():
        target = root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
    if args.preview_pack:
        with ZipFile(args.preview_pack, "w", ZIP_DEFLATED) as pack:
            pack.writestr("pack.mcmeta", json_bytes({"pack": {"pack_format": 34, "description": "MyHD2 hive entrance preview"}}))
            for relative, data in assets.items():
                if not relative.endswith((".obj", ".mtl")):
                    pack.writestr(relative, preview if relative == key else data)
    print(f"Exported {face_count} textured faces")


if __name__ == "__main__":
    main()
