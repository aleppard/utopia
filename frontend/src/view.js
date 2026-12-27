/** Keep the view within the map while leaving the whole avatar on screen. */
export function clampViewAxis(viewPixel, avatarPixel, screenPixels, mapPixels, avatarSize) {
    const mapMax = Math.max(0, mapPixels - screenPixels);
    const min = Math.max(0, avatarPixel + avatarSize - screenPixels);
    const max = Math.min(mapMax, avatarPixel);
    return Math.max(min, Math.min(max, viewPixel));
}

/** Keep tile drawing on whole pixels while keeping the drawn avatar visible. */
export function clampViewToWholePixels(viewPixel, avatarPixel, screenPixels, mapPixels, avatarSize) {
    return clampViewAxis(Math.round(viewPixel), Math.round(avatarPixel),
                         Math.round(screenPixels), mapPixels, avatarSize);
}
