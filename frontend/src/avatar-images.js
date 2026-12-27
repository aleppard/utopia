////////////////////////////////////////////////////////////////////////////////

import {TILE_SIZE} from './configuration';
import * as Direction from './direction';
import {Region} from './region';

const AVATAR_IMAGE_URL = '/api/v0/avatar.png';

export class AvatarImages {
    constructor() {
        this.images = new Map();
    }

    load(avatarId) {
        return new Promise((resolve, reject) => {
            const image = new Image();
            image.addEventListener('load', () => {
                this.images.set(avatarId, image);
                resolve(image);
            });
            image.addEventListener('error', (error) => reject(error));
            image.src = AVATAR_IMAGE_URL + "?id=" + avatarId;
        });
    }

    /**
     * Convert a direction where the avatar is facing to
     * the row in the composite image that has the avatar image facing
     * that direction.
     */
    directionToRowNumber(direction, fourFrameAvatar) {
        if (fourFrameAvatar) {
            if (direction === Direction.WEST) return 0;
            if (direction === Direction.EAST) return 1;
            if (direction === Direction.NORTH) return 2;
            if (direction === Direction.SOUTH) return 3;
            if (direction === Direction.NORTH_WEST) return 4;
            if (direction === Direction.NORTH_EAST) return 5;
            if (direction === Direction.SOUTH_WEST) return 6;
            if (direction === Direction.SOUTH_EAST) return 7;
            return 3;
        }

        if (direction === Direction.NORTH) {
            return 3;
        }
        else if (direction === Direction.WEST) {
            return 1;
        }
        else if (direction === Direction.SOUTH) {
            return 0;
        }
        else {
            return 2;
        }
    }

    /**
     * Return avatar composite image. Call getRegion() to find the region
     * in the avatar composite image to use.
     */
    get(avatarId) {
        return this.images.get(avatarId);
    }

    /**
     * Return the region in the avatar image that corresponds to the avatar
     * facing in the given direction.
     */
    getRegion(direction, avatarId) {
        const image = this.images.get(avatarId);
        const fourFrameAvatar = image.naturalWidth === 4 * TILE_SIZE;
        const rowNumber = this.directionToRowNumber(direction, fourFrameAvatar);

        // @todo Animate the frames for each direction.
        const columnNumber = 1;

        return new Region(columnNumber * TILE_SIZE,
                          rowNumber * TILE_SIZE,
                          TILE_SIZE,
                          TILE_SIZE);
    }
}
