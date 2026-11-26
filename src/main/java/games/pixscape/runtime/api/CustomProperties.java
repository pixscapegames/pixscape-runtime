package games.pixscape.runtime.api;

import games.pixscape.runtime.property.PropertyType;

/**
 * {@code HIGH_LEVEL} read-only custom properties of a Runtime entity, tileset or tile definition.
 *
 * <p>Supports {@link PropertyType#STRING}, {@link PropertyType#BOOLEAN},
 * {@link PropertyType#INTEGER}, {@link PropertyType#FLOAT}, {@link PropertyType#COLOR}, and
 * {@link PropertyType#OBJECT}, recursively nested {@link PropertyType#CLASS}/{@link PropertyType#LIST} values and
 * {@link PropertyType#ENUM} values with embedded definitions. FLOAT uses double storage. COLOR
 * values are packed RGBA8888 integers ({@code 0xRRGGBBAA}). Explicit
 * {@link PropertyType#IMPORTED} values expose their source type and payload through
 * {@link #getImportedValue(String)}. Studio converts Tiled file properties to STRING,
 * preserving the declared path text, and skips unsupported property types with warnings.</p>
 *
 * <p>Property names are case-sensitive. Missing properties use the supplied getter fallback;
 * existing properties of the wrong type throw an {@link IllegalStateException}. A stale entity
 * reference or an entity without a custom-properties component behaves like an empty set.</p>
 */
public interface CustomProperties {
    int size();

    boolean isEmpty();

    boolean contains(String name);

    /**
     * Returns the declared type, or {@code null} when the property is absent.
     */
    PropertyType typeOf(String name);

    String getString(String name, String fallback);

    boolean getBoolean(String name, boolean fallback);

    int getInt(String name, int fallback);

    /** Explicit single-precision read. Use getDouble for lossless FLOAT access. */
    float getFloat(String name, float fallback);

    double getDouble(String name, double fallback);

    /** Null when absent, a size-zero view for an empty LIST, throws for wrong type. */
    ListProperty getListValue(String name);

    /** Null when absent; throws for wrong type. Includes the persisted definition. */
    EnumProperty getEnumValue(String name);

    /**
     * Returns a packed RGBA8888 COLOR value ({@code 0xRRGGBBAA}), or {@code fallback} when
     * absent.
     */
    int getColorRgba8888(String name, int fallback);

    /**
     * Returns an OBJECT property's persistent Pixscape entity stable ID, or {@code fallback}
     * when absent. {@code -1} represents no referenced entity. Resolve a positive stable ID
     * through {@link EntitiesAPI#ofStableId(int)} when an entity reference is required.
     */
    int getObjectStableId(String name, int fallbackStableId);

    /**
     * Returns the read-only nested class value, or {@code null} when the property is absent.
     * An existing property of another type throws an {@link IllegalStateException}.
     */
    ClassProperty getClassValue(String name);

    /**
     * Returns preserved imported data, null when absent; throws for a different property type.
     */
    ImportedProperty getImportedValue(String name);
}
