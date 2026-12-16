package games.pixscape.runtime.service;

import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntArray;

import java.util.IdentityHashMap;

public final class TextureRegistry {

    private TextureRegistry() {
    }

    public static final int MAX_TEXTURE_HANDLE = 4095;

    /** Zero marks an absent resource. Producers must reject it before drawing. */
    public static void checkHandleRange(int handle) {
        if (handle < 0 || handle > MAX_TEXTURE_HANDLE) {
            throw new IllegalArgumentException("Invalid texture handle " + handle);
        }
    }

    public static final int INVALID_HANDLE = 0;
    public static final int WHITE_HANDLE = 1; // reserved for InternalTextures

    private static final IdentityHashMap<Texture, Integer> tex2id = new IdentityHashMap<>();
    private static final Array<Texture> id2tex = new Array<>();

    // 0 invalid, 1 WHITE => start at 2
    private static int nextId = 2;
    // Only descriptor-only pages may return a slot. Raw classic handles can outlive
    // publication in Studio, retained geometry, shadow replay and external batches.
    private static final IntArray available = new IntArray();
    private static int logicalCount;

    /** Cold preflight for a complete scene upload. Does not reserve or recycle handles. */
    public static void requireCapacity(String tag, int count) {
        if (count < 0) throw new IllegalArgumentException("Invalid handle count");
        int remaining = MAX_TEXTURE_HANDLE + 1 - nextId + available.size;
        if (count > remaining) {
            throw new IllegalStateException("TextureRegistry exhausted for '" + tag
                    + "', requested " + count + ", available " + remaining
                    + ", maximum handle " + MAX_TEXTURE_HANDLE);
        }
    }

    private static int allocate(boolean logical) {
        requireCapacity(logical ? "logical page" : "classic texture", 1);
        // Keep the historical monotone order of classic material keys when possible.
        if (available.size > 0 && (logical || nextId > MAX_TEXTURE_HANDLE)) {
            return available.pop();
        }
        return nextId++;
    }

    static int acquirePage() {
        int handle = allocate(true);
        logicalCount++;
        return handle;
    }

    static void retirePage(int handle) {
        available.add(handle);
        logicalCount--;
    }

    private static void ensureCapacityForHandle(int handle) {
        int idx = handle - 1;
        while (id2tex.size <= idx) id2tex.add(null);
    }

    /**
     * Assigns (or reassigns) a reserved handle to a given texture.
     */
    public static void reserveHandle(int handle, Texture t) {
        if (handle != WHITE_HANDLE) {
            throw new IllegalArgumentException("Only the internal white handle is reserved, got " + handle);
        }
        if (t == null) {
            throw new IllegalArgumentException("texture is null");
        }

        // If this texture already had another handle, this is a caller inconsistency.
        Integer prev = tex2id.get(t);
        if (prev != null && prev != handle) {
            throw new IllegalStateException("Texture already registered with handle=" + prev + ", cannot reserve " + handle);
        }

        Texture oldAtHandle = getByHandle(handle);
        if (oldAtHandle != null && oldAtHandle != t) {
            tex2id.remove(oldAtHandle);
        }
        tex2id.put(t, handle);

        ensureCapacityForHandle(handle);
        id2tex.set(handle - 1, t);
    }

    public static int handleOf(Texture t) {
        if (t == null) return INVALID_HANDLE;

        Integer id = tex2id.get(t);
        if (id != null) return id;

        int idNew = allocate(false);
        tex2id.put(t, idNew);
        ensureCapacityForHandle(idNew);
        id2tex.set(idNew - 1, t);

        return idNew;
    }

    /**
     * Returns the existing handle for {@code texture} without registering it.
     *
     * <p>This lookup is safe for render submission: an absent texture returns
     * {@link #INVALID_HANDLE} and does not change registry state.</p>
     */
    public static int findHandle(Texture texture) {
        if (texture == null) return INVALID_HANDLE;
        Integer handle = tex2id.get(texture);
        return handle != null ? handle : INVALID_HANDLE;
    }

    public static Texture getByHandle(int handle) {
        int idx = handle - 1;
        if (idx < 0 || idx >= id2tex.size) return null;
        return id2tex.get(idx);
    }

    public static void clear() {
        if (logicalCount != 0) {
            throw new IllegalStateException("Cannot clear registry with active logical pages: " + logicalCount);
        }
        available.clear();
        tex2id.clear();
        id2tex.clear();
        nextId = 2;
    }

    /**
     * Lifecycle boundary only; releases the object reference without recycling its handle.
     */
    public static void release(Texture texture) {
        if (findHandle(texture) == WHITE_HANDLE) return;
        Integer handle = tex2id.remove(texture);
        if (handle != null && handle != WHITE_HANDLE && handle - 1 < id2tex.size) id2tex.set(handle - 1, null);
    }
}
