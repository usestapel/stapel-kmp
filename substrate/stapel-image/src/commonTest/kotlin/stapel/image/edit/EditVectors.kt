package stapel.image.edit

/**
 * The vectors of `src/commonTest/resources/image-edit/` as constants (Kotlin/Native tests cannot read files). `VectorFilesTest` (jvm) fails when
 * a constant and its file differ: edit the file, then paste it here.
 */
internal object EditVectors {
    /** `image-edit/geometry.json`. */
    const val GEOMETRY: String = """{
  "description": "Geometry vectors of the stapel.image-edit format. Floats: compare within 0.01.",
  "scaleFactor": [
    {"frame": {"width": 800, "height": 600}, "expect": 1.0},
    {"frame": {"width": 1000, "height": 1000}, "expect": 1.0},
    {"frame": {"width": 1500, "height": 800}, "expect": 1.5},
    {"frame": {"width": 3024, "height": 4032}, "expect": 4.032},
    {"frame": {"width": 4000, "height": 3000}, "expect": 4.0},
    {"frame": {"width": 8000, "height": 1000}, "expect": 6.0},
    {"frame": {"width": 12000, "height": 9000}, "expect": 6.0},
    {"frame": {"width": 640, "height": 1136}, "expect": 1.136}
  ],
  "lineWidth": [
    {"thickness": "thin", "frame": {"width": 800, "height": 600}, "expect": 3},
    {"thickness": "medium", "frame": {"width": 800, "height": 600}, "expect": 6},
    {"thickness": "bold", "frame": {"width": 800, "height": 600}, "expect": 10},
    {"thickness": "thin", "frame": {"width": 1000, "height": 1000}, "expect": 3},
    {"thickness": "medium", "frame": {"width": 1000, "height": 1000}, "expect": 6},
    {"thickness": "bold", "frame": {"width": 1000, "height": 1000}, "expect": 10},
    {"thickness": "thin", "frame": {"width": 1500, "height": 800}, "expect": 5},
    {"thickness": "medium", "frame": {"width": 1500, "height": 800}, "expect": 9},
    {"thickness": "bold", "frame": {"width": 1500, "height": 800}, "expect": 15},
    {"thickness": "thin", "frame": {"width": 3024, "height": 4032}, "expect": 12},
    {"thickness": "medium", "frame": {"width": 3024, "height": 4032}, "expect": 24},
    {"thickness": "bold", "frame": {"width": 3024, "height": 4032}, "expect": 40},
    {"thickness": "thin", "frame": {"width": 4000, "height": 3000}, "expect": 12},
    {"thickness": "medium", "frame": {"width": 4000, "height": 3000}, "expect": 24},
    {"thickness": "bold", "frame": {"width": 4000, "height": 3000}, "expect": 40},
    {"thickness": "thin", "frame": {"width": 8000, "height": 1000}, "expect": 18},
    {"thickness": "medium", "frame": {"width": 8000, "height": 1000}, "expect": 36},
    {"thickness": "bold", "frame": {"width": 8000, "height": 1000}, "expect": 60},
    {"thickness": "thin", "frame": {"width": 12000, "height": 9000}, "expect": 18},
    {"thickness": "medium", "frame": {"width": 12000, "height": 9000}, "expect": 36},
    {"thickness": "bold", "frame": {"width": 12000, "height": 9000}, "expect": 60},
    {"thickness": "thin", "frame": {"width": 640, "height": 1136}, "expect": 3},
    {"thickness": "medium", "frame": {"width": 640, "height": 1136}, "expect": 7},
    {"thickness": "bold", "frame": {"width": 640, "height": 1136}, "expect": 11}
  ],
  "fontSize": [
    {"thickness": "thin", "frame": {"width": 800, "height": 600}, "expect": 16},
    {"thickness": "medium", "frame": {"width": 800, "height": 600}, "expect": 26},
    {"thickness": "bold", "frame": {"width": 800, "height": 600}, "expect": 38},
    {"thickness": "thin", "frame": {"width": 1000, "height": 1000}, "expect": 16},
    {"thickness": "medium", "frame": {"width": 1000, "height": 1000}, "expect": 26},
    {"thickness": "bold", "frame": {"width": 1000, "height": 1000}, "expect": 38},
    {"thickness": "thin", "frame": {"width": 1500, "height": 800}, "expect": 24},
    {"thickness": "medium", "frame": {"width": 1500, "height": 800}, "expect": 39},
    {"thickness": "bold", "frame": {"width": 1500, "height": 800}, "expect": 57},
    {"thickness": "thin", "frame": {"width": 3024, "height": 4032}, "expect": 65},
    {"thickness": "medium", "frame": {"width": 3024, "height": 4032}, "expect": 105},
    {"thickness": "bold", "frame": {"width": 3024, "height": 4032}, "expect": 153},
    {"thickness": "thin", "frame": {"width": 4000, "height": 3000}, "expect": 64},
    {"thickness": "medium", "frame": {"width": 4000, "height": 3000}, "expect": 104},
    {"thickness": "bold", "frame": {"width": 4000, "height": 3000}, "expect": 152},
    {"thickness": "thin", "frame": {"width": 8000, "height": 1000}, "expect": 96},
    {"thickness": "medium", "frame": {"width": 8000, "height": 1000}, "expect": 156},
    {"thickness": "bold", "frame": {"width": 8000, "height": 1000}, "expect": 228},
    {"thickness": "thin", "frame": {"width": 12000, "height": 9000}, "expect": 96},
    {"thickness": "medium", "frame": {"width": 12000, "height": 9000}, "expect": 156},
    {"thickness": "bold", "frame": {"width": 12000, "height": 9000}, "expect": 228},
    {"thickness": "thin", "frame": {"width": 640, "height": 1136}, "expect": 18},
    {"thickness": "medium", "frame": {"width": 640, "height": 1136}, "expect": 30},
    {"thickness": "bold", "frame": {"width": 640, "height": 1136}, "expect": 43}
  ],
  "arrowHead": [
    {"from": {"x": 0, "y": 0}, "to": {"x": 100, "y": 0}, "width": 6, "expect": {"left": {"x": 81.8135, "y": 10.5}, "right": {"x": 81.8135, "y": -10.5}, "length": 21.0}},
    {"from": {"x": 100, "y": 100}, "to": {"x": 100, "y": 300}, "width": 10, "expect": {"left": {"x": 82.5, "y": 269.6891}, "right": {"x": 117.5, "y": 269.6891}, "length": 35.0}},
    {"from": {"x": 50, "y": 50}, "to": {"x": 60, "y": 60}, "width": 6, "expect": {"left": {"x": 54.5359, "y": 58.5359}, "right": {"x": 58.5359, "y": 54.5359}, "length": 5.6569}},
    {"from": {"x": 0, "y": 0}, "to": {"x": 300, "y": 400}, "width": 2, "expect": {"left": {"x": 290.8038, "y": 396.0718}, "right": {"x": 298.8038, "y": 390.0718}, "length": 10}},
    {"from": {"x": 10, "y": 10}, "to": {"x": 10, "y": 10}, "width": 6, "expect": null},
    {"from": {"x": 200, "y": 100}, "to": {"x": 0, "y": 0}, "width": 24, "expect": {"left": {"x": 83.8491, "y": -5.0329}, "right": {"x": 46.2831, "y": 70.099}, "length": 84.0}}
  ],
  "outline": [
    {"color": "#e5484d", "expect": "#ffffff"},
    {"color": "#f5a524", "expect": "#1a1a1a"},
    {"color": "#30a46c", "expect": "#ffffff"},
    {"color": "#0091ff", "expect": "#ffffff"},
    {"color": "#ffffff", "expect": "#1a1a1a"},
    {"color": "#1a1a1a", "expect": "#ffffff"},
    {"color": "#a0a0a0", "expect": "#ffffff"},
    {"color": "#a1a1a1", "expect": "#1a1a1a"}
  ],
  "meaningful": [
    {"shape": {"type": "rect", "color": "#e5484d", "width": 6, "rect": {"x": 0, "y": 0, "width": 2, "height": 2}}, "expect": true},
    {"shape": {"type": "rect", "color": "#e5484d", "width": 6, "rect": {"x": 0, "y": 0, "width": 1.99, "height": 40}}, "expect": false},
    {"shape": {"type": "line", "color": "#e5484d", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 2, "y": 0}]}, "expect": true},
    {"shape": {"type": "line", "color": "#e5484d", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 1, "y": 1}]}, "expect": false},
    {"shape": {"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 5, "y": 5}, {"x": 5, "y": 7}]}, "expect": true},
    {"shape": {"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 5, "y": 5}]}, "expect": false},
    {"shape": {"type": "pencil", "color": "#e5484d", "width": 6, "points": [{"x": 5, "y": 5}, {"x": 5, "y": 5}]}, "expect": true},
    {"shape": {"type": "pencil", "color": "#e5484d", "width": 6, "points": [{"x": 5, "y": 5}]}, "expect": false},
    {"shape": {"type": "text", "color": "#e5484d", "size": 26, "points": [{"x": 5, "y": 5}], "text": "ok"}, "expect": true},
    {"shape": {"type": "text", "color": "#e5484d", "size": 26, "points": [{"x": 5, "y": 5}], "text": "  \n "}, "expect": false}
  ],
  "text": [
    {"shape": {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 10, "y": 20}], "text": "one"}, "baselines": [46.0], "blockHeight": 32.5, "outlineWidth": 4.3333},
    {"shape": {"type": "text", "color": "#ffffff", "size": 40, "points": [{"x": 0, "y": 0}], "text": "a\nb\nc"}, "baselines": [40.0, 90.0, 140.0], "blockHeight": 150.0, "outlineWidth": 6.6667},
    {"shape": {"type": "text", "color": "#ffffff", "size": 16, "points": [{"x": 100, "y": 50}], "text": "x\r\ny"}, "baselines": [66.0, 86.0], "blockHeight": 40.0, "outlineWidth": 2.6667}
  ],
  "clampCrop": [
    {"rect": {"x": -50, "y": -20, "width": 300, "height": 200}, "frame": {"width": 800, "height": 600}, "expect": {"x": 0, "y": 0, "width": 300, "height": 200}},
    {"rect": {"x": 700, "y": 500, "width": 300, "height": 300}, "frame": {"width": 800, "height": 600}, "expect": {"x": 500, "y": 300, "width": 300, "height": 300}},
    {"rect": {"x": 10, "y": 10, "width": 5, "height": 5}, "frame": {"width": 800, "height": 600}, "expect": {"x": 10, "y": 10, "width": 32, "height": 32}},
    {"rect": {"x": 0, "y": 0, "width": 2000, "height": 2000}, "frame": {"width": 800, "height": 600}, "expect": {"x": 0, "y": 0, "width": 800, "height": 600}},
    {"rect": {"x": 10, "y": 10, "width": 5, "height": 5}, "frame": {"width": 20, "height": 800}, "expect": {"x": 0, "y": 10, "width": 20, "height": 32}}
  ],
  "cropHandleAt": [
    {"point": {"x": 100, "y": 100}, "rect": {"x": 100, "y": 100, "width": 400, "height": 300}, "radius": 10, "expect": "topLeft"},
    {"point": {"x": 108, "y": 106}, "rect": {"x": 100, "y": 100, "width": 400, "height": 300}, "radius": 10, "expect": "topLeft"},
    {"point": {"x": 109, "y": 106}, "rect": {"x": 100, "y": 100, "width": 400, "height": 300}, "radius": 10, "expect": "inside"},
    {"point": {"x": 150, "y": 150}, "rect": {"x": 100, "y": 100, "width": 400, "height": 300}, "radius": 10, "expect": "inside"},
    {"point": {"x": 499, "y": 401}, "rect": {"x": 100, "y": 100, "width": 400, "height": 300}, "radius": 10, "expect": "bottomRight"},
    {"point": {"x": 90, "y": 90}, "rect": {"x": 100, "y": 100, "width": 400, "height": 300}, "radius": 20, "expect": "topLeft"},
    {"point": {"x": 300, "y": 250}, "rect": {"x": 100, "y": 100, "width": 400, "height": 300}, "radius": 400, "expect": "bottomRight"},
    {"point": {"x": 600, "y": 50}, "rect": {"x": 100, "y": 100, "width": 400, "height": 300}, "radius": 10, "expect": null},
    {"point": {"x": 300, "y": 90}, "rect": {"x": 100, "y": 100, "width": 400, "height": 300}, "radius": 10, "expect": null}
  ],
  "grabRadius": [
    {"density": 1, "pixelsPerFramePixel": 1, "expect": 44.0},
    {"density": 3, "pixelsPerFramePixel": 0.5, "expect": 264.0},
    {"density": 2.625, "pixelsPerFramePixel": 0.25, "expect": 462.0},
    {"density": 2, "pixelsPerFramePixel": 4, "expect": 22.0}
  ]
}
"""

    /** `image-edit/transforms.json`. */
    const val TRANSFORMS: String = """{
  "description": "Transform vectors: apply `ops` in order to `input` (cw = turn the picture a quarter clockwise, ccw, mirrorH = flip left to right, mirrorV = flip top to bottom); the result must equal `expect`. sourceToFrame: an upright source pixel and the frame pixel it lands on.",
  "edits": [
    {"name": "clockwise", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}, "ops": ["cw"], "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 1, "mirrored": false, "crop": {"x": 150, "y": 0, "width": 150, "height": 200}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 280, "y": 10}, {"x": 280, "y": 110}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 200, "y": 50, "width": 40, "height": 100}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 200}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 100, "y": 300}, {"x": 90, "y": 320}, {"x": 40, "y": 340}]}]}},
    {"name": "counter-clockwise", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}, "ops": ["ccw"], "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 3, "mirrored": false, "crop": {"x": 0, "y": 200, "width": 150, "height": 200}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 20, "y": 390}, {"x": 20, "y": 290}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 60, "y": 250, "width": 40, "height": 100}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 100, "y": 200}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 200, "y": 100}, {"x": 210, "y": 80}, {"x": 260, "y": 60}]}]}},
    {"name": "four-turns-are-identity", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}, "ops": ["cw", "cw", "cw", "cw"], "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}},
    {"name": "mirror", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}, "ops": ["mirrorH"], "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": true, "crop": {"x": 200, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 390, "y": 20}, {"x": 290, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 250, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 100, "y": 200}, {"x": 80, "y": 210}, {"x": 60, "y": 260}]}]}},
    {"name": "mirror-twice-is-identity", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}, "ops": ["mirrorH", "mirrorH"], "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}},
    {"name": "mirror-then-clockwise", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}, "ops": ["mirrorH", "cw"], "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 3, "mirrored": true, "crop": {"x": 150, "y": 200, "width": 150, "height": 200}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 280, "y": 390}, {"x": 280, "y": 290}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 200, "y": 250, "width": 40, "height": 100}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 200}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 100, "y": 100}, {"x": 90, "y": 80}, {"x": 40, "y": 60}]}]}},
    {"name": "clockwise-then-mirror", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}, "ops": ["cw", "mirrorH"], "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 1, "mirrored": true, "crop": {"x": 0, "y": 0, "width": 150, "height": 200}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 20, "y": 10}, {"x": 20, "y": 110}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 60, "y": 50, "width": 40, "height": 100}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 100, "y": 200}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 200, "y": 300}, {"x": 210, "y": 320}, {"x": 260, "y": 340}]}]}},
    {"name": "vertical-flip", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}, "ops": ["mirrorV"], "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 2, "mirrored": true, "crop": {"x": 0, "y": 150, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 280}, {"x": 110, "y": 280}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 200, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 200}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 100}, {"x": 320, "y": 90}, {"x": 340, "y": 40}]}]}},
    {"name": "clockwise-then-vertical-flip", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 200, "height": 150}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 10, "y": 20}, {"x": 110, "y": 20}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 50, "y": 60, "width": 100, "height": 40}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 100}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 300, "y": 200}, {"x": 320, "y": 210}, {"x": 340, "y": 260}]}]}, "ops": ["cw", "mirrorV"], "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 400, "height": 300}, "quarterTurns": 3, "mirrored": true, "crop": {"x": 150, "y": 200, "width": 150, "height": 200}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 6, "points": [{"x": 280, "y": 390}, {"x": 280, "y": 290}]}, {"type": "rect", "color": "#30a46c", "width": 6, "rect": {"x": 200, "y": 250, "width": 40, "height": 100}}, {"type": "text", "color": "#ffffff", "size": 26, "points": [{"x": 200, "y": 200}], "text": "Hi"}, {"type": "pencil", "color": "#0091ff", "width": 3, "points": [{"x": 100, "y": 100}, {"x": 90, "y": 80}, {"x": 40, "y": 60}]}]}}
  ],
  "sourceToFrame": [
    {"source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "point": {"x": 0, "y": 0}, "expect": {"x": 0, "y": 0}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "point": {"x": 400, "y": 0}, "expect": {"x": 400, "y": 0}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": false, "point": {"x": 100, "y": 50}, "expect": {"x": 100, "y": 50}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": true, "point": {"x": 0, "y": 0}, "expect": {"x": 400, "y": 0}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": true, "point": {"x": 400, "y": 0}, "expect": {"x": 0, "y": 0}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 0, "mirrored": true, "point": {"x": 100, "y": 50}, "expect": {"x": 300, "y": 50}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 1, "mirrored": false, "point": {"x": 0, "y": 0}, "expect": {"x": 300, "y": 0}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 1, "mirrored": false, "point": {"x": 400, "y": 0}, "expect": {"x": 300, "y": 400}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 1, "mirrored": false, "point": {"x": 100, "y": 50}, "expect": {"x": 250, "y": 100}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 1, "mirrored": true, "point": {"x": 0, "y": 0}, "expect": {"x": 0, "y": 0}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 1, "mirrored": true, "point": {"x": 400, "y": 0}, "expect": {"x": 0, "y": 400}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 1, "mirrored": true, "point": {"x": 100, "y": 50}, "expect": {"x": 50, "y": 100}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 2, "mirrored": false, "point": {"x": 0, "y": 0}, "expect": {"x": 400, "y": 300}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 2, "mirrored": false, "point": {"x": 400, "y": 0}, "expect": {"x": 0, "y": 300}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 2, "mirrored": false, "point": {"x": 100, "y": 50}, "expect": {"x": 300, "y": 250}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 2, "mirrored": true, "point": {"x": 0, "y": 0}, "expect": {"x": 0, "y": 300}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 2, "mirrored": true, "point": {"x": 400, "y": 0}, "expect": {"x": 400, "y": 300}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 2, "mirrored": true, "point": {"x": 100, "y": 50}, "expect": {"x": 100, "y": 250}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 3, "mirrored": false, "point": {"x": 0, "y": 0}, "expect": {"x": 0, "y": 400}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 3, "mirrored": false, "point": {"x": 400, "y": 0}, "expect": {"x": 0, "y": 0}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 3, "mirrored": false, "point": {"x": 100, "y": 50}, "expect": {"x": 50, "y": 300}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 3, "mirrored": true, "point": {"x": 0, "y": 0}, "expect": {"x": 300, "y": 400}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 3, "mirrored": true, "point": {"x": 400, "y": 0}, "expect": {"x": 300, "y": 0}},
    {"source": {"width": 400, "height": 300}, "quarterTurns": 3, "mirrored": true, "point": {"x": 100, "y": 50}, "expect": {"x": 250, "y": 300}}
  ]
}
"""

    /** `image-edit/format-read.json`. */
    const val FORMAT_READ: String = """{
  "description": "Read vectors: decode `input`, encode the result, compare with `expect` as JSON values (numbers by value: 6 equals 6.0). `\"error\"`: the reader must refuse the document. The first case is the spec's example.",
  "cases": [
    {"name": "canonical-example", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 4032, "height": 3024}, "quarterTurns": 1, "mirrored": false, "crop": {"x": 200, "y": 400, "width": 2400, "height": 2400}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 24, "points": [{"x": 600, "y": 900}, {"x": 1400, "y": 1500}]}, {"type": "pencil", "color": "#0091ff", "width": 24, "points": [{"x": 300, "y": 2000}, {"x": 340, "y": 2050}, {"x": 420, "y": 2080}]}, {"type": "rect", "color": "#30a46c", "width": 24, "rect": {"x": 1500, "y": 1600, "width": 600, "height": 400}}, {"type": "line", "color": "#1a1a1a", "width": 12, "points": [{"x": 100, "y": 100}, {"x": 900, "y": 100}]}, {"type": "text", "color": "#ffffff", "size": 104, "points": [{"x": 620, "y": 700}], "text": "Tap here\nthen here"}]}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 4032, "height": 3024}, "quarterTurns": 1, "mirrored": false, "crop": {"x": 200, "y": 400, "width": 2400, "height": 2400}, "shapes": [{"type": "arrow", "color": "#e5484d", "width": 24, "points": [{"x": 600, "y": 900}, {"x": 1400, "y": 1500}]}, {"type": "pencil", "color": "#0091ff", "width": 24, "points": [{"x": 300, "y": 2000}, {"x": 340, "y": 2050}, {"x": 420, "y": 2080}]}, {"type": "rect", "color": "#30a46c", "width": 24, "rect": {"x": 1500, "y": 1600, "width": 600, "height": 400}}, {"type": "line", "color": "#1a1a1a", "width": 12, "points": [{"x": 100, "y": 100}, {"x": 900, "y": 100}]}, {"type": "text", "color": "#ffffff", "size": 104, "points": [{"x": 620, "y": 700}], "text": "Tap here\nthen here"}]}},
    {"name": "minimal", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 10, "height": 20}}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 10, "height": 20}, "quarterTurns": 0, "mirrored": false, "shapes": []}},
    {"name": "legacy-text-width-is-size", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "text", "color": "#e5484d", "width": 26, "points": [{"x": 10, "y": 10}], "text": "old"}]}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "text", "color": "#e5484d", "size": 26, "points": [{"x": 10, "y": 10}], "text": "old"}]}},
    {"name": "unknown-shape-kept-verbatim-unknown-fields-ignored", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "blur", "radius": 12, "rect": {"x": 1, "y": 2, "width": 3, "height": 4}, "future": {"a": [1, 2]}}, {"type": "line", "color": "#e5484d", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 50, "y": 0}], "dash": [4, 2], "opacity": 0.5}], "layers": ["x"], "author": "someone"}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "blur", "radius": 12, "rect": {"x": 1, "y": 2, "width": 3, "height": 4}, "future": {"a": [1, 2]}}, {"type": "line", "color": "#e5484d", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 50, "y": 0}]}]}},
    {"name": "newer-version-read-by-the-same-rules", "input": {"format": "stapel.image-edit", "version": 7, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "rect", "color": "#e5484d", "width": 6, "rect": {"x": 1, "y": 1, "width": 10, "height": 10}}]}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "rect", "color": "#e5484d", "width": 6, "rect": {"x": 1, "y": 1, "width": 10, "height": 10}}]}},
    {"name": "colours-normalised-bad-colour-dropped", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "line", "color": "#ABC", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 50, "y": 0}]}, {"type": "line", "color": "red", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 50, "y": 0}]}, {"type": "line", "color": "#e5484d80", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 50, "y": 0}]}, {"type": "line", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 50, "y": 0}]}]}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "line", "color": "#aabbcc", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 50, "y": 0}]}]}},
    {"name": "meaningless-and-malformed-shapes-dropped", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "rect", "color": "#e5484d", "width": 6, "rect": {"x": 0, "y": 0, "width": 1, "height": 40}}, {"type": "line", "color": "#e5484d", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 1, "y": 1}]}, {"type": "pencil", "color": "#e5484d", "width": 6, "points": [{"x": 3, "y": 3}]}, {"type": "text", "color": "#e5484d", "size": 26, "points": [{"x": 3, "y": 3}], "text": "  "}, {"type": "text", "color": "#e5484d", "size": 26, "points": [], "text": "no anchor"}, {"type": "arrow", "color": "#e5484d", "width": 0, "points": [{"x": 0, "y": 0}, {"x": 50, "y": 0}]}, {"type": "arrow", "color": "#e5484d", "width": "6", "points": [{"x": 0, "y": 0}, {"x": 50, "y": 0}]}, {"type": "rect", "color": "#e5484d", "width": 6}, {"color": "#e5484d", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 50, "y": 0}]}, "not an object", {"type": "line", "color": "#e5484d", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 10, "y": 0}, {"x": 30, "y": 40}]}]}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "line", "color": "#e5484d", "width": 6, "points": [{"x": 0, "y": 0}, {"x": 30, "y": 40}]}]}},
    {"name": "crop-clamped-into-the-frame", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "crop": {"x": -100, "y": 500, "width": 300, "height": 300}, "shapes": []}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 300, "width": 300, "height": 300}, "shapes": []}},
    {"name": "full-frame-crop-omitted", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 0, "y": 0, "width": 800, "height": 600}, "shapes": []}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": []}},
    {"name": "crop-in-the-turned-frame", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 1, "mirrored": false, "crop": {"x": 0, "y": 700, "width": 600, "height": 200}, "shapes": []}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 1, "mirrored": false, "crop": {"x": 0, "y": 600, "width": 600, "height": 200}, "shapes": []}},
    {"name": "quarter-turns-normalised", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 5, "mirrored": true, "shapes": []}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 1, "mirrored": true, "shapes": []}},
    {"name": "negative-quarter-turns", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": -1, "mirrored": false, "shapes": []}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 3, "mirrored": false, "shapes": []}},
    {"name": "numbers-rounded-to-two-decimals", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "line", "color": "#e5484d", "width": 6.0, "points": [{"x": 10.123, "y": 20.987}, {"x": 100.5, "y": 7}]}]}, "expect": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "line", "color": "#e5484d", "width": 6, "points": [{"x": 10.12, "y": 20.99}, {"x": 100.5, "y": 7}]}]}},
    {"name": "error-missing-format", "input": {"version": 1, "source": {"width": 10, "height": 10}}, "expect": "error"},
    {"name": "error-foreign-format", "input": {"format": "something-else", "version": 1, "source": {"width": 10, "height": 10}}, "expect": "error"},
    {"name": "error-missing-version", "input": {"format": "stapel.image-edit", "source": {"width": 10, "height": 10}}, "expect": "error"},
    {"name": "error-version-zero", "input": {"format": "stapel.image-edit", "version": 0, "source": {"width": 10, "height": 10}}, "expect": "error"},
    {"name": "error-bad-source", "input": {"format": "stapel.image-edit", "version": 1, "source": {"width": 0, "height": 10}}, "expect": "error"},
    {"name": "error-not-an-object", "input": [1, 2, 3], "expect": "error"}
  ]
}
"""

    /** `image-edit/render.json`. */
    const val RENDER: String = """{
  "description": "Render vectors. `source`: an upright picture of four flat quadrants (top-left, top-right, bottom-left, bottom-right colours), `small` 800x600 or `large` 4000x3000, encoded as a JPEG by the platform (and, in one platform test, stored turned with an EXIF orientation). Export each `edit` under the 1920x1080 upload policy at the 2048 px working resolution: the result must be `output` pixels; each probe must match its colour within 48 per channel (encoders differ, so pixels are compared, never bytes). `text`: the ink of a label (fill and outline, anything differing from `background` by more than 60 in some channel inside `window`) must have its bounding box edges inside the given [min, max] ranges: glyphs come from the platform's font, so only geometry is held, never glyph pixels.",
  "sources": {"small": {"width": 800, "height": 600, "quadrants": ["#2040c0", "#20c040", "#c0c020", "#c02080"]}, "large": {"width": 4000, "height": 3000, "quadrants": ["#2040c0", "#20c040", "#c0c020", "#c02080"]}},
  "tolerance": 48,
  "cases": [
    {"name": "marks", "source": "small", "edit": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 0, "mirrored": false, "shapes": [{"type": "rect", "color": "#e5484d", "width": 12, "rect": {"x": 100, "y": 100, "width": 200, "height": 150}}, {"type": "line", "color": "#ffffff", "width": 10, "points": [{"x": 450, "y": 80}, {"x": 750, "y": 80}]}, {"type": "arrow", "color": "#1a1a1a", "width": 10, "points": [{"x": 450, "y": 450}, {"x": 700, "y": 450}]}, {"type": "pencil", "color": "#0091ff", "width": 10, "points": [{"x": 100, "y": 400}, {"x": 150, "y": 450}, {"x": 200, "y": 400}, {"x": 250, "y": 450}]}, {"type": "text", "color": "#e5484d", "size": 40, "points": [{"x": 560, "y": 330}], "text": "Hi"}]}, "output": {"width": 800, "height": 600}, "probes": [{"x": 100, "y": 175, "color": "#e5484d", "why": "rect left edge"}, {"x": 200, "y": 175, "color": "#2040c0", "why": "inside the rect: the picture"}, {"x": 300, "y": 120, "color": "#e5484d", "why": "rect right edge"}, {"x": 600, "y": 80, "color": "#ffffff", "why": "line"}, {"x": 600, "y": 40, "color": "#20c040", "why": "above the line"}, {"x": 550, "y": 450, "color": "#1a1a1a", "why": "arrow shaft"}, {"x": 685, "y": 459, "color": "#1a1a1a", "why": "arrow head, left leg (+y side)"}, {"x": 685, "y": 441, "color": "#1a1a1a", "why": "arrow head, right leg (-y side)"}, {"x": 660, "y": 500, "color": "#c02080", "why": "below the head"}, {"x": 110, "y": 409, "color": "#0091ff", "why": "pencil start"}, {"x": 50, "y": 550, "color": "#c0c020", "why": "bottom-left quadrant"}, {"x": 750, "y": 550, "color": "#c02080", "why": "bottom-right quadrant"}, {"x": 20, "y": 20, "color": "#2040c0", "why": "top-left quadrant"}, {"x": 780, "y": 20, "color": "#20c040", "why": "top-right quadrant"}], "text": [{"window": {"x": 520, "y": 315, "width": 240, "height": 85}, "background": "#c02080", "left": [548, 575], "top": [330, 355], "right": [580, 660], "bottom": [360, 382]}]},
    {"name": "turned-and-cropped", "source": "small", "edit": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 1, "mirrored": false, "crop": {"x": 100, "y": 200, "width": 400, "height": 400}, "shapes": [{"type": "arrow", "color": "#1a1a1a", "width": 8, "points": [{"x": 150, "y": 250}, {"x": 450, "y": 250}]}, {"type": "rect", "color": "#e5484d", "width": 10, "rect": {"x": 50, "y": 150, "width": 100, "height": 100}}]}, "output": {"width": 400, "height": 400}, "probes": [{"x": 100, "y": 120, "color": "#c0c020", "why": "output top-left: the source's bottom-left"}, {"x": 300, "y": 120, "color": "#2040c0", "why": "output top-right: the source's top-left"}, {"x": 100, "y": 300, "color": "#c02080", "why": "output bottom-left: the source's bottom-right"}, {"x": 300, "y": 300, "color": "#20c040", "why": "output bottom-right: the source's top-right"}, {"x": 120, "y": 50, "color": "#1a1a1a", "why": "arrow, drawn in frame pixels, moved by the crop"}, {"x": 50, "y": 20, "color": "#e5484d", "why": "rect right edge, partly cropped away"}, {"x": 25, "y": 25, "color": "#c0c020", "why": "inside the rect"}]},
    {"name": "flipped-vertically", "source": "small", "edit": {"format": "stapel.image-edit", "version": 1, "source": {"width": 800, "height": 600}, "quarterTurns": 2, "mirrored": true, "shapes": [{"type": "line", "color": "#ffffff", "width": 10, "points": [{"x": 100, "y": 100}, {"x": 300, "y": 100}]}]}, "output": {"width": 800, "height": 600}, "probes": [{"x": 50, "y": 500, "color": "#2040c0", "why": "bottom-left: the source's top-left"}, {"x": 750, "y": 500, "color": "#20c040", "why": "bottom-right: the source's top-right"}, {"x": 50, "y": 50, "color": "#c0c020", "why": "top-left: the source's bottom-left"}, {"x": 750, "y": 50, "color": "#c02080", "why": "top-right: the source's bottom-right"}, {"x": 200, "y": 100, "color": "#ffffff", "why": "line"}]},
    {"name": "large-cropped", "source": "large", "edit": {"format": "stapel.image-edit", "version": 1, "source": {"width": 4000, "height": 3000}, "quarterTurns": 0, "mirrored": false, "crop": {"x": 2000, "y": 1500, "width": 2000, "height": 1500}, "shapes": [{"type": "rect", "color": "#1a1a1a", "width": 30, "rect": {"x": 2500, "y": 2000, "width": 1000, "height": 500}}]}, "output": {"width": 1024, "height": 768}, "probes": [{"x": 256, "y": 384, "color": "#1a1a1a", "why": "rect left edge"}, {"x": 512, "y": 384, "color": "#c02080", "why": "inside the rect"}, {"x": 900, "y": 700, "color": "#c02080", "why": "the source's bottom-right quarter"}, {"x": 512, "y": 256, "color": "#1a1a1a", "why": "rect top edge"}]},
    {"name": "large-mirrored", "source": "large", "edit": {"format": "stapel.image-edit", "version": 1, "source": {"width": 4000, "height": 3000}, "quarterTurns": 0, "mirrored": true, "shapes": []}, "output": {"width": 1440, "height": 1080}, "probes": [{"x": 100, "y": 100, "color": "#20c040", "why": "top-left: the source's top-right"}, {"x": 1340, "y": 100, "color": "#2040c0", "why": "top-right: the source's top-left"}, {"x": 100, "y": 980, "color": "#c02080", "why": "bottom-left: the source's bottom-right"}, {"x": 1340, "y": 980, "color": "#c0c020", "why": "bottom-right: the source's bottom-left"}]}
  ]
}
"""

    /** File name → text, for the drift check against the files. */
    val ALL: Map<String, String> = mapOf("geometry.json" to GEOMETRY, "transforms.json" to TRANSFORMS, "format-read.json" to FORMAT_READ, "render.json" to RENDER)
}
