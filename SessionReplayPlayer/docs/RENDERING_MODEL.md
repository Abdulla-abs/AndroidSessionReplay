# Rendering Model

## Coordinate system

Recorded coordinates are absolute pixels in the source window. The player maps them into the available viewport:

```text
scale = min(viewportWidth / sourceWidth, viewportHeight / sourceHeight)
playerX = recordedX * scale + offsetX
playerY = recordedY * scale + offsetY
```

The default mode preserves aspect ratio. A stretch mode may be added later for diagnostics.

## Render order

1. Player background.
2. Screenshot/keyframe base, if present.
3. Structured nodes in recorded z-order.
4. Touch and scroll overlays.
5. Optional node bounds and inspector overlays.

## Structured nodes

The renderer should support, at minimum:

- container rectangles
- text
- images and placeholders
- background colors
- alpha
- clipping
- rounded corners
- scroll offsets

Unsupported properties must degrade visibly and predictably rather than silently changing layout.

## Screenshot frames

Screenshot frames are visual fallbacks for Canvas, complex animations and independent windows. They should use the same coordinate metadata as structured frames and may be rendered as a complete base layer.

## Inspector

Selecting a node should show its ID, type, bounds, text mask status, visibility and timestamp. The inspector is diagnostic and must not change replay state.

## Captured ImageView content

The PNG spans the node bounds and includes the transparent area around the drawable. The desktop player places it over the node background and applies the effective node alpha once. Resource decoding reports the player's ability to display the recording.
