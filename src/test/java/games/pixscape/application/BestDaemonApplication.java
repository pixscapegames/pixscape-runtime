package games.pixscape.application;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.GameObjectInstance;
import games.pixscape.runtime.engine.PixscapeEngine;

public class BestDaemonApplication extends ApplicationAdapter {
    static final float SPEED = 300f;

    PixscapeEngine engine;
    GameObjectInstance instance;
    EntityRef batmanEntity;
    EntityRef batmanAnimation;

    Vector2 velocity = new Vector2();
    Vector2 position = new Vector2();

    @Override
    public void create() {
        // Engine
        engine = new PixscapeEngine();

        FileHandle projectFile = Gdx.files.internal(PixscapeEngine.RUNTIME_DIR_NAME + "/bdd-test-1.json");

        engine.loadProject(projectFile.parent().parent());

        engine.loadScene("MainScene")
                .applyFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);

        instance = engine.api().gameObjects().spawn("batman", 0, 0);
        batmanEntity = instance.root();
        batmanAnimation = instance.requireMember("player");

        Gdx.app.log("test","started");


    }


    @Override
    public void resize(int width, int height) {
        engine.resize(width, height);

    }

    @Override
    public void render() {
        Gdx.gl.glClearColor(0.2f, 0.2f, 0.2f, 1f);
        Gdx.gl.glClear(GL30.GL_COLOR_BUFFER_BIT);

        float delta = Math.min(0.05f, Gdx.graphics.getDeltaTime());


        if (Gdx.input.isKeyPressed(Input.Keys.D)){
            velocity.x = SPEED;
        } else if (Gdx.input.isKeyPressed(Input.Keys.A)){
            velocity.x = -SPEED;
        } else {
            velocity.x = 0;
        }

        if (Gdx.input.isKeyPressed(Input.Keys.W)){
            velocity.y = SPEED;
        } else if (Gdx.input.isKeyPressed(Input.Keys.S)){
            velocity.y = -SPEED;
        } else {
            velocity.y = 0;
        }

        position.mulAdd(velocity, delta);
        batmanEntity.transform().setPosition(position.x, position.y);

        if (velocity.x > 0) {
            batmanAnimation.sprite().setFlip(false, false);
        } else if (velocity.x < 0) {
            batmanAnimation.sprite().setFlip(true, false);
        }

        // If switch animation
        if (Gdx.input.isKeyJustPressed(Input.Keys.R)){
            // The game could have crashed because an object lacks an animation, but i’ve added a safeguard here.
            if (batmanAnimation.animation().hasAnimation("basic-chr-run", "default")){
                batmanAnimation.animation().play("basic-chr-run", "default");
            }
        }

        if (Gdx.input.isKeyJustPressed(Input.Keys.T)){
            if (batmanAnimation.animation().hasAnimation("fred-run", "default")){
                batmanAnimation.animation().play("fred-run", "default");
            }
        }

        if (Gdx.input.isKeyJustPressed(Input.Keys.Y)){
            batmanAnimation.animation().play("fred-idle", "default");
        }


        engine.update(delta);
        engine.render();
    }


    @Override
    public void dispose() {
        engine.dispose();
    }

    public static void main(String[] args) {
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();

        config.setWindowedMode(800, 600);
        config.setOpenGLEmulation(Lwjgl3ApplicationConfiguration.GLEmulation.GL30, 3, 2);

        config.setTitle("Basic Test");

        new Lwjgl3Application(new BestDaemonApplication(), config);
    }
}
