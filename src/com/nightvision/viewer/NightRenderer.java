package com.nightvision.viewer;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Two passes.
 * 1) Camera frame -> offscreen buffer: amplify, smooth neighbours, blend with the previous frame.
 * 2) Offscreen buffer -> screen: shadow boost, contrast, brightness, phosphor tint, grain, goggle mask.
 */
final class NightRenderer implements GLSurfaceView.Renderer {

    interface Listener {
        void onSurfaceReady(SurfaceTexture texture);
        void onSnapshot(Bitmap bitmap);
    }

    // Written by the UI thread, read by the GL thread.
    volatile float gain = 3f;
    volatile float brightness = 0f;
    volatile float contrast = 1.15f;
    volatile float shadows = 0.4f;
    volatile float smoothing = 0.55f;
    volatile float zoom = 1f;
    volatile float grain = 0.3f;
    volatile int mode = 0;          // 0 green, 1 white, 2 amber, 3 colour
    volatile boolean goggles = true;
    volatile boolean snapshotRequested = false;
    volatile boolean resetHistory = true;
    private volatile int camWidth = 1280, camHeight = 720;
    private volatile boolean swapAxes = true;

    private final Listener listener;
    private final GLSurfaceView view;
    private final FloatBuffer quad;
    private final float[] texMatrix = new float[16];

    private SurfaceTexture surfaceTexture;
    private volatile boolean frameAvailable;
    private boolean hasFrame;
    private int cameraTex;
    private int accumulate, display;
    private final int[] fbo = new int[2];
    private final int[] fboTex = new int[2];
    private int bufW, bufH, current;
    private int viewW = 1, viewH = 1;
    private float time;

    NightRenderer(GLSurfaceView view, Listener listener) {
        this.view = view;
        this.listener = listener;
        float[] v = {-1, -1, 1, -1, -1, 1, 1, 1};
        quad = ByteBuffer.allocateDirect(v.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(v).position(0);
        Matrix.setIdentityM(texMatrix, 0);
    }

    void setCameraSize(int width, int height, boolean swap) {
        camWidth = width;
        camHeight = height;
        swapAxes = swap;
        resetHistory = true;
    }

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        accumulate = program(Shaders.VERTEX, Shaders.ACCUMULATE);
        display = program(Shaders.VERTEX, Shaders.DISPLAY);

        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        cameraTex = t[0];
        configure(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTex);

        // Old buffers died with the old context.
        bufW = bufH = 0;
        hasFrame = false;
        frameAvailable = false;
        surfaceTexture = new SurfaceTexture(cameraTex);
        surfaceTexture.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            @Override
            public void onFrameAvailable(SurfaceTexture st) {
                frameAvailable = true;
                view.requestRender();
            }
        });
        listener.onSurfaceReady(surfaceTexture);
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        viewW = width;
        viewH = height;
    }

    @Override
    public void onDrawFrame(GL10 unused) {
        boolean fresh = frameAvailable;
        if (fresh) {
            frameAvailable = false;
            surfaceTexture.updateTexImage();
            surfaceTexture.getTransformMatrix(texMatrix);
            hasFrame = true;
        }
        if (!hasFrame) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glClearColor(0, 0, 0, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            return;
        }
        ensureBuffers();
        // Only new camera frames go into the history, so slider redraws do not double-count.
        if (fresh) {
            accumulatePass();
        }
        displayPass();

        if (snapshotRequested) {
            snapshotRequested = false;
            listener.onSnapshot(readScreen());
        }
    }

    private void accumulatePass() {
        int previous = current;
        current = 1 - current;
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[current]);
        GLES20.glViewport(0, 0, bufW, bufH);
        GLES20.glUseProgram(accumulate);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTex);
        set(accumulate, "uCamera", 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex[previous]);
        set(accumulate, "uHistory", 1);

        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(accumulate, "uTexMatrix"), 1, false, texMatrix, 0);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(accumulate, "uTexel"), 1f / camWidth, 1f / camHeight);
        set(accumulate, "uGain", gain);
        set(accumulate, "uSmoothing", smoothing);
        set(accumulate, "uReset", resetHistory ? 1f : 0f);
        resetHistory = false;
        draw(accumulate);
    }

    private void displayPass() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, viewW, viewH);
        GLES20.glUseProgram(display);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex[current]);
        set(display, "uImage", 0);

        // Centre-crop so the picture fills the screen without stretching.
        float viewAspect = viewW / (float) viewH;
        float imageAspect = bufW / (float) bufH;
        float sx = 1, sy = 1;
        if (imageAspect > viewAspect) sx = viewAspect / imageAspect;
        else sy = imageAspect / viewAspect;
        GLES20.glUniform2f(GLES20.glGetUniformLocation(display, "uCrop"), sx / zoom, sy / zoom);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(display, "uView"), viewW, viewH);
        set(display, "uBrightness", brightness);
        set(display, "uContrast", contrast);
        set(display, "uShadows", shadows);
        set(display, "uGrain", grain);
        set(display, "uMode", (float) mode);
        set(display, "uGoggles", goggles ? 1f : 0f);
        time = (time + 0.017f) % 10f;
        set(display, "uTime", time);
        draw(display);
    }

    private void ensureBuffers() {
        int w = swapAxes ? camHeight : camWidth;
        int h = swapAxes ? camWidth : camHeight;
        if (w == bufW && h == bufH) return;
        if (bufW != 0) {
            GLES20.glDeleteFramebuffers(2, fbo, 0);
            GLES20.glDeleteTextures(2, fboTex, 0);
        }
        bufW = w;
        bufH = h;
        GLES20.glGenFramebuffers(2, fbo, 0);
        GLES20.glGenTextures(2, fboTex, 0);
        for (int i = 0; i < 2; i++) {
            configure(GLES20.GL_TEXTURE_2D, fboTex[i]);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[i]);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, fboTex[i], 0);
        }
        resetHistory = true;
    }

    private Bitmap readScreen() {
        ByteBuffer pixels = ByteBuffer.allocateDirect(viewW * viewH * 4).order(ByteOrder.nativeOrder());
        GLES20.glReadPixels(0, 0, viewW, viewH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
        pixels.position(0);
        Bitmap raw = Bitmap.createBitmap(viewW, viewH, Bitmap.Config.ARGB_8888);
        raw.copyPixelsFromBuffer(pixels);
        android.graphics.Matrix flip = new android.graphics.Matrix();
        flip.preScale(1, -1);
        return Bitmap.createBitmap(raw, 0, 0, viewW, viewH, flip, false);
    }

    private void draw(int program) {
        int pos = GLES20.glGetAttribLocation(program, "aPosition");
        GLES20.glEnableVertexAttribArray(pos);
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private static void set(int program, String name, float value) {
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, name), value);
    }

    private static void set(int program, String name, int value) {
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, name), value);
    }

    private static void configure(int target, int texture) {
        GLES20.glBindTexture(target, texture);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    private static int program(String vertex, String fragment) {
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertex));
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment));
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("Link failed: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    private static int shader(int type, String source) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, source);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("Compile failed: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }
}
