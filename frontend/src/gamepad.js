import * as Direction from './direction.js';

const DEAD_ZONE = 0.5;

/** Convert a standard gamepad's D-pad or left stick to one of eight directions. */
export function directionFromGamepad(gamepad) {
    if (!gamepad || !gamepad.connected || gamepad.mapping !== 'standard') return null;

    const buttons = gamepad.buttons;
    const up = !!(buttons[12] && buttons[12].pressed);
    const down = !!(buttons[13] && buttons[13].pressed);
    const left = !!(buttons[14] && buttons[14].pressed);
    const right = !!(buttons[15] && buttons[15].pressed);
    if (up || down || left || right) {
        return Direction.fromAxes(Number(right) - Number(left), Number(down) - Number(up));
    }

    const x = gamepad.axes[0] || 0;
    const y = gamepad.axes[1] || 0;
    return Direction.fromAxes(Math.abs(x) >= DEAD_ZONE ? Math.sign(x) : 0,
                              Math.abs(y) >= DEAD_ZONE ? Math.sign(y) : 0);
}

/** Read the right stick independently so the avatar can move while panning. */
export function viewFromGamepad(gamepad) {
    if (!gamepad || !gamepad.connected || gamepad.mapping !== 'standard') return [0, 0];

    const x = gamepad.axes[2] || 0;
    const y = gamepad.axes[3] || 0;
    return [Math.abs(x) >= DEAD_ZONE ? Math.sign(x) : 0,
            Math.abs(y) >= DEAD_ZONE ? Math.sign(y) : 0];
}
