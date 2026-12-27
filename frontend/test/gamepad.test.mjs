import assert from 'node:assert/strict';
import test from 'node:test';

import {directionFromGamepad, viewFromGamepad} from '../src/gamepad.js';
import {clampViewAxis} from '../src/view.js';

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

test('left stick uses the dominant axis outside its dead zone', () => {
    assert.equal(directionFromGamepad(gamepad({axes: [0.1, -0.8]})), 'north');
    assert.equal(directionFromGamepad(gamepad({axes: [0.9, 0.3]})), 'east');
    assert.equal(directionFromGamepad(gamepad({axes: [-0.9, 0.3]})), 'west');
    assert.equal(directionFromGamepad(gamepad({axes: [0.1, 0.8]})), 'south');
    assert.equal(directionFromGamepad(gamepad({axes: [0.2, -0.2]})), null);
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
});
