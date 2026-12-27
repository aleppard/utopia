import assert from 'node:assert/strict';
import test from 'node:test';

import {directionFromGamepad, viewFromGamepad} from '../src/gamepad.js';
import {clampViewAxis, clampViewToWholePixels} from '../src/view.js';

function gamepad({axes = [0, 0], pressed = []} = {}) {
    const buttons = Array.from({length: 16}, (_, index) => ({pressed: pressed.includes(index)}));
    return {connected: true, mapping: 'standard', axes, buttons};
}

test('D-pad selects each cardinal direction', () => {
    assert.equal(directionFromGamepad(gamepad({pressed: [12]})), 'north');
    assert.equal(directionFromGamepad(gamepad({pressed: [13]})), 'south');
    assert.equal(directionFromGamepad(gamepad({pressed: [14]})), 'west');
    assert.equal(directionFromGamepad(gamepad({pressed: [15]})), 'east');
});

test('left stick uses each axis outside its dead zone', () => {
    assert.equal(directionFromGamepad(gamepad({axes: [0.1, -0.8]})), 'north');
    assert.equal(directionFromGamepad(gamepad({axes: [0.9, 0.3]})), 'east');
    assert.equal(directionFromGamepad(gamepad({axes: [-0.9, 0.3]})), 'west');
    assert.equal(directionFromGamepad(gamepad({axes: [0.1, 0.8]})), 'south');
    assert.equal(directionFromGamepad(gamepad({axes: [-0.8, -0.8]})), 'northwest');
    assert.equal(directionFromGamepad(gamepad({axes: [0.8, -0.8]})), 'northeast');
    assert.equal(directionFromGamepad(gamepad({axes: [-0.8, 0.8]})), 'southwest');
    assert.equal(directionFromGamepad(gamepad({axes: [0.8, 0.8]})), 'southeast');
    assert.equal(directionFromGamepad(gamepad({axes: [0.2, -0.2]})), null);
});

test('D-pad combines adjoining buttons into diagonal directions', () => {
    assert.equal(directionFromGamepad(gamepad({pressed: [12, 14]})), 'northwest');
    assert.equal(directionFromGamepad(gamepad({pressed: [12, 15]})), 'northeast');
    assert.equal(directionFromGamepad(gamepad({pressed: [13, 14]})), 'southwest');
    assert.equal(directionFromGamepad(gamepad({pressed: [13, 15]})), 'southeast');
});

test('D-pad takes priority and disconnected pads do not move', () => {
    assert.equal(directionFromGamepad(gamepad({pressed: [14], axes: [1, 0]})), 'west');
    assert.equal(directionFromGamepad({...gamepad({pressed: [12]}), connected: false}), null);
});

test('right stick pans on both axes independently of avatar controls', () => {
    assert.deepEqual(viewFromGamepad(gamepad({axes: [1, 0, -0.8, 0.9], pressed: [12]})), [-1, 1]);
    assert.deepEqual(viewFromGamepad(gamepad({axes: [0, 0, 0.2, -0.2]})), [0, 0]);
    assert.deepEqual(viewFromGamepad({...gamepad({axes: [0, 0, 1, 1]}), connected: false}), [0, 0]);
});

test('camera stays within the map and keeps the avatar fully visible', () => {
    assert.equal(clampViewAxis(-20, 160, 128, 640, 32), 64);
    assert.equal(clampViewAxis(500, 160, 128, 640, 32), 160);
    assert.equal(clampViewAxis(900, 608, 128, 640, 32), 512);
    assert.equal(clampViewAxis(50, 32, 128, 96, 32), 0);
    const camera = clampViewToWholePixels(103.7, 160.4, 128, 640, 32);
    assert.equal(camera, 104);
    assert.equal(Number.isInteger(camera), true);
    assert.ok(Math.round(160.4) >= camera);
    assert.ok(Math.round(160.4) + 32 <= camera + 128);
    assert.equal(clampViewToWholePixels(700.8, 607.6, 128, 640, 32), 512);
    assert.equal(clampViewToWholePixels(100.2, 100.4, 32, 640, 32), 100);
});
