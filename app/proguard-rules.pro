# AndroidSVG 1.4 needs no rules of its own: its only reflection is on android.graphics.Canvas (CanvasLegacy), and
# SVGImageView, which reflects on itself, is not used. Checked against its classes.jar on 2026-12-06.
# Zip4j 2.12.0 needs none either: no reflection, no services; its cryptography asks the platform by algorithm names.
