import * as Direction from './direction.js';

const DEAD_ZONE = 0.5;

/** Convert a standard gamepad's D-pad or left stick to one movement direction. */
export function directionFromGamepad(gamepad) {
    if (!gamepad || !gamepad.connected || gamepad.mapping !== 'standard') return null;

    const buttons = gamepad.buttons;
    if (buttons[12] && buttons[12].pressed) return Direction.NORTH;
    if (buttons[13] && buttons[13].pressed) return Direction.SOUTH;
    if (buttons[14] && buttons[14].pressed) return Direction.WEST;
    if (buttons[15] && buttons[15].pressed) return Direction.EAST;

    const x = gamepad.axes[0] || 0;
    const y = gamepad.axes[1] || 0;
    if (Math.max(Math.abs(x), Math.abs(y)) < DEAD_ZONE) return null;
    if (Math.abs(x) > Math.abs(y)) return x < 0 ? Direction.WEST : Direction.EAST;
    return y < 0 ? Direction.NORTH : Direction.SOUTH;
}

/** Read the right stick independently so the avatar can move while panning. */
export function viewFromGamepad(gamepad) {
    if (!gamepad || !gamepad.connected || gamepad.mapping !== 'standard') return [0, 0];

    const x = gamepad.axes[2] || 0;
    const y = gamepad.axes[3] || 0;
    return [Math.abs(x) >= DEAD_ZONE ? Math.sign(x) : 0,
            Math.abs(y) >= DEAD_ZONE ? Math.sign(y) : 0];
}
