////////////////////////////////////////////////////////////////////////////////

export const NORTH = "north"
export const EAST = "east"
export const SOUTH = "south"
export const WEST = "west"
export const NORTH_WEST = "northwest"
export const NORTH_EAST = "northeast"
export const SOUTH_WEST = "southwest"
export const SOUTH_EAST = "southeast"

/** Return the direction represented by horizontal and vertical input. */
export function fromAxes(x, y) {
    if (y < 0) return x < 0 ? NORTH_WEST : x > 0 ? NORTH_EAST : NORTH;
    if (y > 0) return x < 0 ? SOUTH_WEST : x > 0 ? SOUTH_EAST : SOUTH;
    if (x < 0) return WEST;
    if (x > 0) return EAST;
    return null;
}

export function toAxes(direction) {
    switch (direction) {
        case NORTH_WEST: return [-1, -1];
        case NORTH_EAST: return [1, -1];
        case SOUTH_WEST: return [-1, 1];
        case SOUTH_EAST: return [1, 1];
        case NORTH: return [0, -1];
        case SOUTH: return [0, 1];
        case WEST: return [-1, 0];
        case EAST: return [1, 0];
        default: return [0, 0];
    }
}

/** Return a movement vector with the requested total distance. */
export function step(direction, distance) {
    const [x, y] = toAxes(direction);
    const length = Math.hypot(x, y);
    return length ? [x * distance / length, y * distance / length] : [0, 0];
}

/**
 * Given a start coordindate and an end coordinate, return a direction
 * we would need to travel to go from the start to the end coordinate.
 */
export function find(start, end) {
    return fromAxes(Math.sign(end[0] - start[0]), Math.sign(end[1] - start[1]));
}
