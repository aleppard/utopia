////////////////////////////////////////////////////////////////////////////////

// Frame rate when moving avatar.
// @todo Rename to FRAME_RATE when we animate the background image.
export const MOVE_FRAME_COUNT_PER_SECOND = 60;

// Distance to move the avatar per frame. Diagonal movement uses fractional
// pixels on each axis to keep the same total speed as straight movement.
export const MOVE_PIXEL_COUNT = 4;

// Width and height of tile in pixels.
export const TILE_SIZE = 32;

// We batch tiles together in 2D batches called quads. We load tiles as
// quads rather than loading them individually. The quad size must
// divide the map width and height and align with its start coordinates.
export const QUAD_SIZE = 8;
