package games.pixscape.runtime.teavm;

import org.teavm.extension.spi.substitution.SimpleSubstitutionPolicy;
import org.teavm.extension.spi.substitution.SubstitutionSink;

/** Only the depth write mask requires a WebGL boolean query. */
public final class DepthPolicy extends SimpleSubstitutionPolicy {
    @Override
    public void contribute(SubstitutionSink sink) {
        sink.selectClasses("games.pixscape.runtime.render.lighting.LightingGlState"::equals)
                .packagePrefix("web");
    }
}
