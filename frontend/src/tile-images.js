////////////////////////////////////////////////////////////////////////////////

const TILE_IMAGE_URL = '/api/v0/tile.png';

export class TileImages {
    constructor() {
        this.images = new Map();
        this.loading = new Map();
    }

    load(tileId) {
        if (this.images.has(tileId)) return Promise.resolve(this.images.get(tileId));
        if (this.loading.has(tileId)) return this.loading.get(tileId);

        const promise = new Promise((resolve, reject) => {
            const image = new Image();
            image.addEventListener('load', () => {
                this.images.set(tileId, image);
                this.loading.delete(tileId);
                resolve(image);
            });
            image.addEventListener('error', (error) => {
                this.loading.delete(tileId);
                reject(error);
            });
            image.src = TILE_IMAGE_URL + "?id=" + tileId;
        });
        this.loading.set(tileId, promise);
        return promise;
    }

    loadAll(tileIds) {
        // @todo It would be good if we could bundle up tile load requests
        // rather than performing a single request per tile.
        return tileIds.map((tileId) => {
            return this.load(tileId);
        });
    }

    /**
     * Return tile image.
     */
    get(tileId) {
        return this.images.get(tileId);
    }
}
