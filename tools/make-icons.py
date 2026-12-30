"""Writes all icons of the app into res/drawable, in one style: round lines, 1.8 wide, on 24 x 24.

    python make-icons.py              writes the icons
    python make-icons.py sheet.svg    also draws all of them on one page, to look at
"""
import math
import pathlib
import sys

OUT = pathlib.Path(__file__).parent.parent / "app/src/main/res/drawable"


def circle(x, y, r):
    return f"M{x - r:g},{y:g}a{r:g},{r:g} 0 1,0 {2 * r:g},0a{r:g},{r:g} 0 1,0 {-2 * r:g},0z"


def star():
    points = [(12 + (8.8 if i % 2 == 0 else 4.1) * math.sin(math.pi * i / 5), 12.7 - (8.8 if i % 2 == 0 else 4.1) * math.cos(math.pi * i / 5)) for i in range(10)]
    return "M" + "L".join(f"{x:.2f},{y:.2f}" for x, y in points) + "z"


def gear():
    path = ""
    teeth = 8
    for i in range(teeth):
        turn = 2 * math.pi * i / teeth - math.pi / 2
        for angle, radius in ((-0.27, 6.7), (-0.17, 9.1), (0.17, 9.1), (0.27, 6.7)):
            x, y = 12 + radius * math.cos(turn + angle), 12 + radius * math.sin(turn + angle)
            path += f"{'L' if path else 'M'}{x:.2f},{y:.2f}"
    return path + "z"


LINE, FULL, BOTH, THICK = "line", "full", "both", "thick"
MIC = "M12,3a3.2,3.2 0 0,1 3.2,3.2v5a3.2,3.2 0 0,1 -6.4,0v-5A3.2,3.2 0 0,1 12,3zM5.4,11.4a6.6,6.6 0 0,0 13.2,0M12,18v3"
REPLAY = "M11,4.7H12a8,8 0 1,1 -8,8M14,1.9L11,4.7l3,2.8"
ICONS = {
    "add": [(LINE, "M12,5v14M5,12h14")],
    "app": [(LINE, "M6,4.5h12a2,2 0 0,1 2,2v11a2,2 0 0,1 -2,2H6a2,2 0 0,1 -2,-2v-11a2,2 0 0,1 2,-2zM4,9h16")],
    "back": [(LINE, "M19.5,12H5M11.5,5.5L5,12l6.5,6.5")],
    "bolt": [(LINE, "M13.2,3L5.5,13.5H12L10.8,21l7.7,-10.5H12z")],
    "both": [(LINE, "M8.3,4.2a2.4,2.4 0 0,1 2.4,2.4v4.2a2.4,2.4 0 0,1 -4.8,0V6.6a2.4,2.4 0 0,1 2.4,-2.4zM3.3,11a5,5 0 0,0 10,0M8.3,16v3.4M16.3,7.6a5.5,5.5 0 0,1 0,7.6M19,5a9.5,9.5 0 0,1 0,12.8")],
    "buttons": [(LINE, "M7.6,7.5h8.8a4.5,4.5 0 0,1 0,9H7.6a4.5,4.5 0 0,1 0,-9z"), (FULL, circle(8.2, 12, 1.15) + circle(12, 12, 1.15) + circle(15.8, 12, 1.15))],
    "call": [(LINE, "M6.4,3.8h1.9a1.6,1.6 0 0,1 1.5,1.15l0.8,2.75a1.6,1.6 0 0,1 -0.45,1.6L8.8,10.6a12.5,12.5 0 0,0 4.6,4.6l1.3,-1.35a1.6,1.6 0 0,1 1.6,-0.45l2.75,0.8a1.6,1.6 0 0,1 1.15,1.5v1.9a2.2,2.2 0 0,1 -2.35,2.2A14.6,14.6 0 0,1 4.2,6.15A2.2,2.2 0 0,1 6.4,3.8z")],
    "camera": [(LINE, "M4.8,7.5h2.7L9.2,5h5.6l1.7,2.5h2.7a1.6,1.6 0 0,1 1.6,1.6v8.3a1.6,1.6 0 0,1 -1.6,1.6H4.8a1.6,1.6 0 0,1 -1.6,-1.6V9.1a1.6,1.6 0 0,1 1.6,-1.6z" + circle(12, 13, 3.3))],
    "check": [(LINE, "M5,12.8l4.6,4.6L19,7.4")],
    "chevron": [(LINE, "M9.5,5.5L16,12l-6.5,6.5")],
    "close": [(LINE, "M6,6l12,12M18,6L6,18")],
    "cut": [(LINE, circle(6.3, 6.5, 2.6) + circle(6.3, 17.5, 2.6) + "M8.5,8L20,17.8M8.5,16L20,6.2")],
    "delete": [(LINE, "M4.5,6.8h15M9.3,6.8V5.2a1.2,1.2 0 0,1 1.2,-1.2h3a1.2,1.2 0 0,1 1.2,1.2v1.6M6.3,6.8l0.8,11.4a2,2 0 0,0 2,1.8h5.8a2,2 0 0,0 2,-1.8l0.8,-11.4M10.2,11v5M13.8,11v5")],
    "down": [(LINE, "M12,5v13.5M6,12.8l6,6 6,-6")],
    "download": [(LINE, "M12,4v11.2M7.3,10.7l4.7,4.7 4.7,-4.7M5,19.8h14")],
    "edit": [(LINE, "M4.3,19.7l1,-4.3L15.7,5a1.9,1.9 0 0,1 2.7,0l0.6,0.6a1.9,1.9 0 0,1 0,2.7L8.6,18.7zM13.8,6.9l3.3,3.3")],
    "eq": [(LINE, "M6,4v7.5M6,16.5V20M12,4v1.5M12,10.5V20M18,4v9.5M18,18.5V20" + circle(6, 14, 2.4) + circle(12, 8, 2.4) + circle(18, 16, 2.4))],
    "flag": [(LINE, "M6,21V4.2h12l-2.6,4.2 2.6,4.2H6")],
    "fork": [(LINE, "M8,3v7.2a4,4 0 0,0 8,0V3M12,14.2V21")],
    "forward": [(LINE, "M13,4.7H12a8,8 0 1,0 8,8M10,1.9l3,2.8 -3,2.8")],
    "full": [(LINE, "M4.5,9V6a1.5,1.5 0 0,1 1.5,-1.5h3M15,4.5h3a1.5,1.5 0 0,1 1.5,1.5v3M19.5,15v3a1.5,1.5 0 0,1 -1.5,1.5h-3M9,19.5H6a1.5,1.5 0 0,1 -1.5,-1.5v-3")],
    "info": [(LINE, circle(12, 12, 8.6) + "M12,11.2v5M12,7.8v0.1")],
    "keys": [(LINE, "M5.2,4.5h13.6a1.6,1.6 0 0,1 1.6,1.6v11.8a1.6,1.6 0 0,1 -1.6,1.6H5.2a1.6,1.6 0 0,1 -1.6,-1.6V6.1a1.6,1.6 0 0,1 1.6,-1.6zM9.2,14v5.3M14.8,14v5.3"), (FULL, "M7.7,5h3v9h-3zM13.3,5h3v9h-3z")],
    "left": [(LINE, "M19,12H5.5M11.2,6l-6,6 6,6")],
    "list": [(LINE, "M4,6h16M4,12h8M4,18h8"), (BOTH, "M16.2,11.8l4.4,3.2 -4.4,3.2z")],
    "longer": [(LINE, "M4,6v12M20,12H8M15.5,7.5L20,12l-4.5,4.5")],
    "loop": [(LINE, "M7.5,5.5H5v13h2.5M16.5,5.5H19v13h-2.5M9.3,12h5.4")],
    "metronome": [(LINE, "M9.4,3.8h5.2l3.6,16.2H5.8zM7,15h10M12,15l6.4,-9.4")],
    "mic": [(LINE, MIC)],
    "minus": [(LINE, "M5,12h14")],
    "more": [(FULL, circle(12, 5.4, 1.6) + circle(12, 12, 1.6) + circle(12, 18.6, 1.6))],
    "mute": [(LINE, "M4.2,9.3h3l5,-4v13.4l-5,-4h-3zM16,9.5l5,5M21,9.5l-5,5")],
    "pause": [(THICK, "M8.4,6.2v11.6M15.6,6.2v11.6")],
    "play": [(BOTH, "M8,5.6l10.6,6.4L8,18.4z")],
    "quiet": [(LINE, "M19.8,14.3A8.3,8.3 0 1,1 9.7,4.2a6.6,6.6 0 0,0 10.1,10.1z")],
    "repeat": [(LINE, "M4.8,11V9.7a3,3 0 0,1 3,-3h11.4M16.2,3.7l3,3 -3,3M19.2,13v1.3a3,3 0 0,1 -3,3H4.8M7.8,20.3l-3,-3 3,-3")],
    "replay": [(LINE, REPLAY)],
    "right": [(LINE, "M5,12h13.5M12.8,6l6,6 -6,6")],
    "screen": [(LINE, "M8.2,3h7.6a2.2,2.2 0 0,1 2.2,2.2v13.6a2.2,2.2 0 0,1 -2.2,2.2H8.2a2.2,2.2 0 0,1 -2.2,-2.2V5.2A2.2,2.2 0 0,1 8.2,3z"), (FULL, circle(12, 12, 2.7))],
    "search": [(LINE, circle(10.6, 10.6, 6.2) + "M15.2,15.2l5,5")],
    "settings": [(LINE, gear() + circle(12, 12, 2.9))],
    "share": [(LINE, circle(17.4, 5.6, 2.5) + circle(6.4, 12, 2.5) + circle(17.4, 18.4, 2.5) + "M8.6,10.7l6.6,-3.8M8.6,13.3l6.6,3.8")],
    "sheet": [(LINE, "M9.3,17.2V5.6l9.4,-2v11.5M9.3,8.9l9.4,-2"), (BOTH, circle(7, 17.2, 2.3) + circle(16.4, 15.1, 2.3))],
    "shorter": [(LINE, "M4,6v12M20,12H9M13.5,7.5L9,12l4.5,4.5")],
    "skip": [(LINE, "M3.5,10v4M6.8,7v10M20.5,10v4M17.2,7v10M10.4,12v0.1M13.6,12v0.1")],
    "speaker": [(LINE, "M4.2,9.3h3l5,-4v13.4l-5,-4h-3zM15.6,8.8a4.6,4.6 0 0,1 0,6.4M18.2,6.2a8.4,8.4 0 0,1 0,11.6")],
    "star": [(BOTH, star())],
    "star_off": [(LINE, star())],
    "start": [(BOTH, "M18,5.8v12.4L8.8,12z"), (LINE, "M5.8,5.6v12.8")],
    "stop": [(FULL, "M8.6,6h6.8a2.6,2.6 0 0,1 2.6,2.6v6.8a2.6,2.6 0 0,1 -2.6,2.6H8.6a2.6,2.6 0 0,1 -2.6,-2.6V8.6A2.6,2.6 0 0,1 8.6,6z")],
    "swap": [(LINE, "M8,19.5v-15M4.4,8.1L8,4.5l3.6,3.6M16,4.5v15M12.4,15.9l3.6,3.6 3.6,-3.6")],
    "text": [(LINE, "M5.4,4.2h13.2a1.9,1.9 0 0,1 1.9,1.9v8.6a1.9,1.9 0 0,1 -1.9,1.9H11.4L7,20.2v-3.6H5.4a1.9,1.9 0 0,1 -1.9,-1.9V6.1a1.9,1.9 0 0,1 1.9,-1.9zM7.8,8.7h8.4M7.8,12.2h5.4")],
    "timer": [(LINE, circle(12, 13.6, 7.3) + "M12,9.6v4.2l2.7,1.6M9.4,2.8h5.2")],
    "turn": [(LINE, "M4.8,11h14.4a1.7,1.7 0 0,1 1.7,1.7v6a1.7,1.7 0 0,1 -1.7,1.7H4.8a1.7,1.7 0 0,1 -1.7,-1.7v-6A1.7,1.7 0 0,1 4.8,11zM5.6,7.4a8.8,8.8 0 0,1 12.4,-0.3M18.3,3.4v3.9h-3.9")],
    "undo": [(LINE, "M4.5,9h10a5,5 0 0,1 0,10H8.5M8.5,4.8L4.3,9l4.2,4.2")],
    "up": [(LINE, "M12,19V5.5M6,11.2l6,-6 6,6")],
    "wave": [(LINE, "M4,10v4M8,6.5v11M12,3.5v17M16,7.5v9M20,10.3v3.4")],
}
WIDTH = {LINE: 1.8, BOTH: 1.8, THICK: 3.8}
MIRRORED = {"back", "chevron", "list"}


def vector(name, parts):
    text = '<!-- Made by tools/make-icons.py -->\n<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
    text += '    android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24"' + (' android:autoMirrored="true"' if name in MIRRORED else "") + ">\n"
    for kind, path in parts:
        text += "    <path"
        if kind in (FULL, BOTH):
            text += ' android:fillColor="#FFFFFFFF"'
        if kind != FULL:
            text += f' android:strokeColor="#FFFFFFFF" android:strokeWidth="{WIDTH[kind]}" android:strokeLineCap="round" android:strokeLineJoin="round"'
        text += f'\n        android:pathData="{path}" />\n'
    return text + "</vector>\n"


def svg(parts, x, y):
    text = f'<g transform="translate({x},{y})" stroke-linecap="round" stroke-linejoin="round">'
    for kind, path in parts:
        text += f'<path d="{path}" fill="{"#10201d" if kind in (FULL, BOTH) else "none"}" stroke="{"none" if kind == FULL else "#10201d"}" stroke-width="{WIDTH.get(kind, 0)}"/>'
    return text + "</g>"


for name, parts in ICONS.items():
    (OUT / f"ic_{name}.xml").write_text(vector(name, parts), encoding="utf-8", newline="\n")
if len(sys.argv) > 1:
    rows = math.ceil(len(ICONS) / 10)
    page = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 340 {rows * 40}" width="1360" height="{rows * 160}"><rect width="100%" height="100%" fill="#fff"/>'
    for i, (name, parts) in enumerate(ICONS.items()):
        x, y = i % 10 * 34 + 5, i // 10 * 40 + 4
        page += svg(parts, x, y) + f'<text x="{x + 12}" y="{y + 32}" font-size="5" text-anchor="middle" fill="#666">{name}</text>'
    pathlib.Path(sys.argv[1]).write_text(page + "</svg>", encoding="utf-8")
