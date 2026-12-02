package org.endercore.android.operator;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.endercore.android.EnderCore;
import org.endercore.android.exception.LauncherException;
import org.endercore.android.exception.NModException;
import org.endercore.android.interf.IFileEnvironment;
import org.endercore.android.interf.IInitializationListener;
import org.endercore.android.interf.implemented.InitializationListener;
import org.endercore.android.mod.nmod.NMod;
import org.endercore.android.operator.instance.GameStorage;
import org.endercore.android.operator.instance.InstanceStorage;
import org.endercore.android.utils.CPUArch;
import org.endercore.android.utils.FileUtils;
import org.endercore.android.utils.NModJsonBean;
import org.endercore.android.utils.CrashHandler;
import org.endercore.android.utils.ElfFile;
import org.endercore.android.utils.LaunchContext;
import org.endercore.android.utils.Patcher;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import dalvik.system.DexClassLoader;
//0.8 comp
import javax.microedition.khronos.egl.EGL10;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.egl.EGLContext;
import javax.microedition.khronos.egl.EGLDisplay;
import javax.microedition.khronos.egl.EGLSurface;

public final class Launcher {
    private final EnderCore core;
    private IInitializationListener listener;
    private final ArrayList<String> patchAssetPath;
    private final ArrayList<String> patchDexPath;
    private final ArrayList<String> patchLibPath;
    private boolean initializedGame;

    private static final String TAG = "EnderCore-Launcher";

    private final static String ASSETS_MAIN_DIR = "endercore" + File.separator + "android";
    private final static String ASSETS_FILE_AGENT_DEX = ASSETS_MAIN_DIR + File.separator + "AgentMainActivity.dex";
    private final static String ASSETS_FILE_CRACKER_DEX = ASSETS_MAIN_DIR + File.separator + "CrackedLicense.dex";
    private final static String NAME_AGENT_DEX = "AgentMainActivity.dex";
    private final static String NAME_CRACKER_DEX = "CrackedLicense.dex";
    private final static String NAME_CPP_SHARED = "libc++_shared.so";
    private final static String NAME_YURAI = "libyurai.so";
    private final static String NAME_SUBSTRATE = "libsubstrate.so";
    private final static String NAME_XHOOK = "libxhook.so";
    private final static String NAME_FMOD = "libfmod.so";
    private final static String NAME_GNUSTL_SHARED = "libgnustl_shared.so";
    private final static String NAME_HTTP_CLIENT = "libHttpClient.Android.so";
    private final static String NAME_MAESDK = "libmaesdk.so";
    private final static String NAME_MEDIA_DECODERS = "libMediaDecoders_Android.so";
    private final static String NAME_PLAYFAB = "libPlayFabMultiplayer.so";
    private final static String NAME_MINECRAFTPE = GamePackage.GAME_LIBRARY;
    private final static String NAME_ENDERCORE = "libendercore.so";
    private final static String NAME_MJSCRIPT = "libmjscript.so";
    private final static String NAME_GAME_GROUP = "libendercore_game.so";
    private final static String LIB_CPP_SHARED = "c++_shared";
    private final static String LIB_YURAI = "yurai";
    private final static String LIB_SUBSTRATE = "substrate";
    private final static String LIB_XHOOK = "xhook";
    private final static String LIB_FMOD = "fmod";
    private final static String LIB_GNUSTL_SHARED = "gnustl_shared";
    private final static String LIB_HTTP_CLIENT = "HttpClient.Android";
    private final static String LIB_MAESDK = "maesdk";
    private final static String LIB_MEDIA_DECODERS = "MediaDecoders_Android";
    private final static String LIB_PLAYFAB = "PlayFabMultiplayer";
    private final static String LIB_MINECRAFTPE = "minecraftpe";
    private final static String LIB_ENDERCORE = "endercore";
    private final static String LIB_MJSCRIPT = "mjscript";
    // Libraries of the game that are loaded one by one
    private final static List<String> SEPARATE_LIBRARIES = Arrays.asList(NAME_CPP_SHARED, NAME_FMOD, NAME_GNUSTL_SHARED,
            NAME_HTTP_CLIENT, NAME_MEDIA_DECODERS, NAME_MAESDK, NAME_PLAYFAB, NAME_MINECRAFTPE);
    private final static String CLASS_MAIN_ACTIVITY = "com.mojang.minecraftpe.MainActivity";
    private final static String[] LIFECYCLE_CLASSES = {
            "Lifecycle", "LifecycleOwner", "LifecycleObserver", "LifecycleRegistry",
            "Lifecycling", "ReflectiveGenericLifecycleObserver", "GenericLifecycleObserver",
            "LifecycleEventObserver", "ClassesInfoCache", "GeneratedAdapter", "OnLifecycleEvent"
            //"FullLifecycleObserver", "FullLifecycleObserverAdapter"
    };

    public Launcher(EnderCore core) {
        initializedGame = false;
        patchAssetPath = new ArrayList<>();
        patchDexPath = new ArrayList<>();
        patchLibPath = new ArrayList<>();
        this.core = core;
        listener = new InitializationListener();
    }

    public ArrayList<NModException> initializeGame(Context context, GamePackage gamePackage) throws LauncherException {
        listener.onStart();
        initializedGame = false;
        patchAssetPath.clear();
        patchDexPath.clear();
        patchLibPath.clear();
        ArrayList<NModException> nModExceptions = null;
        try {
            Log.d(TAG, "Initialization of the game...");

            if (gamePackage == null) {
                throw new LauncherException("GamePackage is null.");
            }

            IFileEnvironment fileEnvironment = core.getFileEnvironment();
            NModManager nModManager = core.getNModManager();
            OptionsManager optionsManager = core.getOptionsManager();
            CrashHandler.getInstance().startGameSession(fileEnvironment, gamePackage.getVersionName());

            listener.onLoadGameFilesStart();
            // deprecated
            // File extraction is handled externally by GamePackageBuilder and NModPreparer
            listener.onLoadGameFilesFinish();

            listener.onLoadJavaLibrariesStart();
            Log.d(TAG, "Patching Dex Files...");
            try {
                // fix 1.17+ on new android
                preloadLauncherLifecycleClasses(context.getClassLoader());

                // Patch Game Dex
                for (int i = 9; i >= 0; --i) {
                    String dexLibName = "classes" + (i == 0 ? "" : i) + ".dex";
                    File path = new File(fileEnvironment.getCodeCacheDirPathForDex(), dexLibName);
                    if (path.exists()) {
                        Log.d(TAG, "Patching: " + dexLibName);
                        listener.onLoadJavaLibrary(dexLibName);
                        if (!path.setReadOnly()) { // Android 15 fix
                            throw new LauncherException("Unable to set file to read-only: " + path.getAbsolutePath());
                        }
                        Patcher.patchDexFile(context.getClassLoader(), path.getAbsolutePath(), fileEnvironment.getCodeCacheDirPathForDexOpt());
                        patchDexPath.add(path.getAbsolutePath());
                        path.setWritable(true);
                    }
                }

                if (optionsManager.getAutoLicense()) {
                    // Crack License Checker
                    Log.d(TAG, "Patching CrackedLicense.dex...");
                    File licenseCrackerDex = new File(fileEnvironment.getCodeCacheDirPathForDex(), NAME_CRACKER_DEX);
                    FileUtils.copy(context.getAssets().open(ASSETS_FILE_CRACKER_DEX), licenseCrackerDex);
                    if (!licenseCrackerDex.setReadOnly()) { // Android 15 fix
                        throw new LauncherException("Unable to set file to read-only: " + licenseCrackerDex.getAbsolutePath());
                    }
                    listener.onLoadJavaLibrary(NAME_CRACKER_DEX);
                    Patcher.patchDexFile(context.getClassLoader(), licenseCrackerDex.getAbsolutePath(), fileEnvironment.getCodeCacheDirPathForDexOpt());
                    patchDexPath.add(licenseCrackerDex.getAbsolutePath());
                    licenseCrackerDex.setWritable(true);
                }
            } catch (Exception e) {
                throw new LauncherException("Exception occurred while loading *.dex file.", e);
            }
            listener.onLoadJavaLibrariesFinish();
            Log.d(TAG, "Dex File Loaded.");

            // Load Native Libs
            listener.onLoadNativeLibrariesStart();
            Log.d(TAG, "Patching Native Libs Dir...");
            try {
                Patcher.patchNativeLibraryDir(context.getClassLoader(), fileEnvironment.getCodeCacheDirPathForNativeLib());
                patchLibPath.add(fileEnvironment.getCodeCacheDirPathForNativeLib());
            } catch (IllegalAccessException | ClassNotFoundException | NoSuchFieldException | NoSuchMethodException | InvocationTargetException | InstantiationException e) {
                throw new LauncherException("Exception occurred while loading *.so file.", e);
            }
            try {
                File nativeLibDir = new File(fileEnvironment.getCodeCacheDirPathForNativeLib());
                List<String> gameLibraries = findGameLibraries(nativeLibDir);
                // Versions that replace malloc link all their libraries at once. The others load libc++_shared.so
                // before the game and on its own. Linked with the game, it would use the game's operator new, which
                // returns null for an empty block, and 1.16.201 crashes on that.
                boolean replacesMalloc = replacesMalloc(nativeLibDir, gameLibraries);
                if (replacesMalloc) {
                    loadLibraryGroup(nativeLibDir, gameLibraries);
                }

                Log.d(TAG, "Loading C++ Shared...");
                if (new File(nativeLibDir, NAME_CPP_SHARED).exists()) {
                    listener.onLoadNativeLibrary(NAME_CPP_SHARED);
                    System.loadLibrary(LIB_CPP_SHARED);
                } else {
                    Log.e(TAG, "Native library " + NAME_CPP_SHARED + " not found in " + nativeLibDir.getAbsolutePath());
                }

                Log.d(TAG, "Loading FMOD...");
                if (new File(nativeLibDir, NAME_FMOD).exists()) {
                    listener.onLoadNativeLibrary(NAME_FMOD);
                    System.loadLibrary(LIB_FMOD);
                } else {
                    Log.e(TAG, "Native library " + NAME_FMOD + " not found in " + nativeLibDir.getAbsolutePath());
                }

                Log.d(TAG, "Loading GNU STL...");
                if (new File(nativeLibDir, NAME_GNUSTL_SHARED).exists()) {
                    listener.onLoadNativeLibrary(NAME_GNUSTL_SHARED);
                    System.loadLibrary(LIB_GNUSTL_SHARED);
                } else {
                    Log.e(TAG, "Native library " + NAME_GNUSTL_SHARED + " not found in " + nativeLibDir.getAbsolutePath());
                }

                // 1.21 stuff
                Log.d(TAG, "Loading HttpClient.Android...");
                if (new File(nativeLibDir, NAME_HTTP_CLIENT).exists()) {
                    listener.onLoadNativeLibrary(NAME_HTTP_CLIENT);
                    System.loadLibrary(LIB_HTTP_CLIENT);
                } else {
                    Log.d(TAG, "Native library " + NAME_HTTP_CLIENT + " not found. Skipping.");
                }

                Log.d(TAG, "Loading MediaDecoders_Android...");
                if (new File(nativeLibDir, NAME_MEDIA_DECODERS).exists()) {
                    listener.onLoadNativeLibrary(NAME_MEDIA_DECODERS);
                    System.loadLibrary(LIB_MEDIA_DECODERS);
                } else {
                    Log.d(TAG, "Native library " + NAME_MEDIA_DECODERS + " not found. Skipping.");
                }

                Log.d(TAG, "Loading MAESDK...");
                if (new File(nativeLibDir, NAME_MAESDK).exists()) {
                    listener.onLoadNativeLibrary(NAME_MAESDK);
                    System.loadLibrary(LIB_MAESDK);
                } else {
                    Log.d(TAG, "Native library " + NAME_MAESDK + " not found. Skipping.");
                }

                Log.d(TAG, "Loading PlayFabMultiplayer...");
                if (new File(nativeLibDir, NAME_PLAYFAB).exists()) {
                    listener.onLoadNativeLibrary(NAME_PLAYFAB);
                    System.loadLibrary(LIB_PLAYFAB);
                } else {
                    Log.d(TAG, "Native library " + NAME_PLAYFAB + " not found. Skipping.");
                }
                // end 1.21 stuff

                if (!replacesMalloc && !SEPARATE_LIBRARIES.containsAll(gameLibraries)) {
                    // The game needs something that isn't loaded above, like libpairipcore.so in 1.26.62
                    loadLibraryGroup(nativeLibDir, gameLibraries);
                }

                Log.d(TAG, "Loading Minecraft Native Library...");
                loadMinecraftNativeLibrary(context, gamePackage.getVersionName());

                Log.d(TAG, "Loading EnderCore Hooks...");
                listener.onLoadNativeLibrary(NAME_YURAI);
                System.loadLibrary(LIB_YURAI);
                listener.onLoadNativeLibrary(NAME_SUBSTRATE);
                System.loadLibrary(LIB_SUBSTRATE);
                listener.onLoadNativeLibrary(NAME_XHOOK);
                System.loadLibrary(LIB_XHOOK);
                listener.onLoadNativeLibrary(NAME_ENDERCORE);
                System.loadLibrary(LIB_ENDERCORE);
                CrashHandler.getInstance().initNative();

                if (optionsManager.getUnlockMjscript()) {
                    listener.onLoadNativeLibrary(NAME_MJSCRIPT);
                    System.loadLibrary(LIB_MJSCRIPT);
                }
            } catch (Error | ClassNotFoundException | IOException error) {
                throw new LauncherException("Load game libraries failed.", error);
            }
            listener.onLoadNativeLibrariesFinish();

            Log.d(TAG, "Native Libs Loaded.");

            // Load Resources
            listener.onLoadResourcesStart();

            Log.d(TAG, "Forming Assets Paths...");
            //  launcher
            patchAssetPath.add(context.getPackageResourcePath());
            //  game
            String basePath = gamePackage.getBaseApkPath();
            patchAssetPath.add(basePath);
            /* In `1.17.30`(beta version unknown), almost all assets files were moved to
             * `split_install_pack.apk`, including `bootstrap.json`, a file that is crucial to
             * launching the game.
             */
            String splitPath = basePath.replace("base.apk", "split_install_pack.apk");
            File splitFile = new File(splitPath);
            if (!splitPath.equals(basePath) && splitFile.exists()) {
                patchAssetPath.add(splitPath);
            }

            listener.onLoadResourcesFinish();

            // Load NMods Native Libs
            if (optionsManager.getUseNMods()) {
                Log.d(TAG, "Loading NMods Native Libs...");
                listener.onLoadNModsStart();
                nModExceptions = new ArrayList<>();

                ArrayList<NMod> enabledNMods = nModManager.getEnabledNMods();
                String[] supportedAbis = CPUArch.getSystemSupportedAbis();

                for (NMod nmod : enabledNMods) {
                    listener.onLoadNMod(nmod);
                    try {
                        NModJsonBean.GameSupportData gameSupport = null;
                        // Find a proper game support
                        for (NModJsonBean.GameSupportData gameSupportData : nmod.getPackageManifest().game_supports) {
                            for (String version : gameSupportData.target_game_versions) {
                                if (Pattern.matches(version, gamePackage.getVersionName())) {
                                    gameSupport = gameSupportData;
                                    break;
                                }
                            }
                            if (gameSupport != null) break;
                        }

                        if (gameSupport == null) {
                            throw new NModException("Cannot find a proper game version support for NMod " + nmod.getUUID() + ".");
                        }

                        // Patch Libs
                        if (gameSupport.native_libs != null) {
                            File nmodSupportDir = null;
                            for (String abi : supportedAbis) {
                                File checkDir = nmod.getFileInGameSupportDir(abi, gameSupport.name);
                                if (checkDir.exists()) {
                                    nmodSupportDir = checkDir;
                                    break;
                                }
                            }

                            if (nmodSupportDir != null) {
                                Patcher.patchNativeLibraryDir(context.getClassLoader(), nmodSupportDir.getAbsolutePath());
                                for (NModJsonBean.NativeLibData nativeLibData : gameSupport.native_libs) {
                                    listener.onLoadNModNativeLibrary(nmod, nativeLibData.name);
                                    System.loadLibrary(nativeLibData.name);
                                }
                            } else {
                                throw new NModException("No target arch found for NMod.");
                            }
                        }

                    } catch (NModException exception) {
                        nModExceptions.add(exception);
                    } catch (Throwable throwable) {
                        nModExceptions.add(new NModException("Failed to load this NMod.", throwable));
                    }
                }
                listener.onLoadNModsFinish();
            }

            // Arrange
            listener.onArrange();
            
            //  game assets
            File gameAssetsPack = new File(fileEnvironment.getCodeCacheFilePathForGameAssets());
            if (gameAssetsPack.exists()) {
                patchAssetPath.add(gameAssetsPack.getAbsolutePath());
            }
            //  nmods patched assets
            File nmodsAssetsDir = new File(fileEnvironment.getCodeCacheDirPathForNModsAssets());
            if (optionsManager.getUseNMods() && nmodsAssetsDir.exists()) {
                patchAssetPath.add(nmodsAssetsDir.getAbsolutePath());
            }

            for (String path : patchAssetPath) {
                Log.d(TAG, "Added asset path: " + path);
            }

            Log.d(TAG, "Game is initialized.");

        } catch (Throwable e) {
            listener.onSuspend();
            throw new LauncherException("Unexpected fatal error caused in game initialization.", e);
        }
        initializedGame = true;
        listener.onFinish();
        return nModExceptions;
    }

    public void startGame(Context context, float resolutionScale) throws LauncherException {
        if (!initializedGame)
            throw new RuntimeException("Game isn't initialized.Please initialize game (Launcher.initializeGame) before start game.");
        try {
            IFileEnvironment fileEnvironment = core.getFileEnvironment();
            File dir = new File(fileEnvironment.getCodeCacheDirPathForDex());
            File agentDexFile = new File(dir, NAME_AGENT_DEX);
            FileUtils.copy(context.getAssets().open(ASSETS_FILE_AGENT_DEX), agentDexFile);
            if (!agentDexFile.setReadOnly()) { // Android 15 fix
                throw new LauncherException("Unable to set file to read-only: " + agentDexFile.getAbsolutePath());
            }
            Patcher.patchDexFile(context.getClassLoader(), agentDexFile.getAbsolutePath(), fileEnvironment.getCodeCacheDirPathForDexOpt());
            patchDexPath.add(agentDexFile.getAbsolutePath());
            DexClassLoader dexClassLoader = new DexClassLoader(agentDexFile.getAbsolutePath(), dir.getAbsolutePath(), null, context.getClass().getClassLoader());
            Class<?> activityClass = dexClassLoader.loadClass("com.mojang.minecraftpe.AgentMainActivity");
            agentDexFile.setWritable(true);
            Intent launchIntent = new Intent(context, activityClass);
            launchIntent.putExtra("ENDERCORE-PATCH-ASSETS", patchAssetPath);
            launchIntent.putExtra("ENDERCORE-PATCH-DEX", patchDexPath);
            launchIntent.putExtra("ENDERCORE-PATCH-LIBS", patchLibPath);
            launchIntent.putExtra("ENDERCORE-PATCH-OPT", fileEnvironment.getCodeCacheDirPathForDexOpt());
            launchIntent.putExtra(LaunchContext.EXTRA_INSTANCE_ID, fileEnvironment.getActiveWorkspaceId());
            launchIntent.putExtra(LaunchContext.EXTRA_RESOLUTION_SCALE, resolutionScale);
            installGameStorage(fileEnvironment);
            context.startActivity(launchIntent);
            Log.d(TAG, "Game started.");
        } catch (Exception e) {
            throw new LauncherException("Start game failed.", e);
        }
    }

    // The game process runs one instance, from here on its storage is that of the instance
    private void installGameStorage(IFileEnvironment fileEnvironment) {
        InstanceStorage storage = new InstanceStorage(new File(fileEnvironment.getInstanceDirPath(fileEnvironment.getActiveWorkspaceId())));
        File sharedSignInDir = core.getOptionsManager().getSharedSignIn()
                ? new File(fileEnvironment.getSharedSignInDirPath()) : null;
        GameStorage.install(new GameStorage(storage, sharedSignInDir));
    }

    public void setGameInitializationListener(IInitializationListener listener) {
        this.listener = listener;
    }

    // fix 1.17+ on new android:
    //  load launcher lifecycle classes before game dex is prepended to avoid mixed AndroidX versions
    private void preloadLauncherLifecycleClasses(ClassLoader classLoader) {
        for (String name : LIFECYCLE_CLASSES) {
            try {
                Class.forName("androidx.lifecycle." + name, false, classLoader);
            } catch (ClassNotFoundException exception) {
                Log.w(TAG, "Launcher lifecycle class is not available: " + name);
            } catch (Throwable throwable) {
                Log.w(TAG, "Unable to preload launcher lifecycle class: " + name, throwable);
            }
        }
        Log.d(TAG, "Launcher lifecycle classes are preloaded before game dex patching.");
    }

    private void loadMinecraftNativeLibrary(Context context, String gameVersionName) throws ClassNotFoundException {
        Log.d(TAG, "MCPE version: " + gameVersionName);
        listener.onLoadNativeLibrary(NAME_MINECRAFTPE);

        if (isMcpeVersion(gameVersionName, "0.1.", "0.2.", "0.3.", "0.4.", "0.5.", "0.6.", "0.7.")) {
            Log.d(TAG, "Loading via Class.forName.");
            Class.forName(CLASS_MAIN_ACTIVITY, true, context.getClassLoader());
            return;
        }

        //0.8 comp
        if (isMcpeVersion(gameVersionName, "0.8.", "0.9.")) {
            Log.d(TAG, "Loading with TemporaryEglContext.");
            try (TemporaryEglContext ignored = TemporaryEglContext.create()) {
                Class.forName(CLASS_MAIN_ACTIVITY, true, context.getClassLoader());
            }
            return;
        }

        System.loadLibrary(LIB_MINECRAFTPE);
    }

    // libminecraftpe.so and the libraries of the game it needs, directly or through each other
    private static List<String> findGameLibraries(File nativeLibDir) throws IOException {
        List<String> libraries = new ArrayList<>();
        libraries.add(NAME_MINECRAFTPE);
        for (int i = 0; i < libraries.size(); i++) {
            for (String dependency : ElfFile.readNeededLibraries(new File(nativeLibDir, libraries.get(i)))) {
                if (!libraries.contains(dependency) && new File(nativeLibDir, dependency).isFile()) {
                    libraries.add(dependency);
                }
            }
        }
        return libraries;
    }

    // Whether a library that comes with the game has its own malloc: libMallocRedirect.so in 1.26.70, while 1.26.62
    // has none. Then all of them have to be linked at once. When each is loaded separately, the linker resolves their
    // symbols apart: the game gets that malloc and libc++_shared.so the one of the system, and memory is freed by the
    // wrong allocator.
    private static boolean replacesMalloc(File nativeLibDir, List<String> gameLibraries) {
        for (String library : gameLibraries) {
            try {
                // libminecraftpe.so is skipped, its symbol table takes long to read
                if (!library.equals(NAME_MINECRAFTPE) && ElfFile.definesSymbol(new File(nativeLibDir, library), "malloc")) {
                    return true;
                }
            } catch (IOException e) {
                // A protected library can have broken section headers, the linker doesn't need them
                Log.w(TAG, "Failed to read the symbols of " + library, e);
            }
        }
        return false;
    }

    // Links the libraries in one linker call, except for those loaded before. The linker can't find them by name in
    // the instance folder, so a generated library needs them all and points DT_RUNPATH there.
    private void loadLibraryGroup(File nativeLibDir, List<String> group) throws IOException {
        File groupLibrary = new File(nativeLibDir, NAME_GAME_GROUP);
        ElfFile.writeNeedingLibrary(groupLibrary, new File(nativeLibDir, NAME_MINECRAFTPE), NAME_GAME_GROUP,
                nativeLibDir.getAbsolutePath(), group);
        listener.onLoadNativeLibrary(NAME_GAME_GROUP);
        System.load(groupLibrary.getAbsolutePath());
    }

    private static boolean isMcpeVersion(String versionName, String... prefixes) {
        if (versionName == null)
            return false;

        for (String prefix : prefixes) {
            if (versionName.startsWith(prefix))
                return true;
        }
        return false;
    }

    //0.8 comp
    private static final class TemporaryEglContext implements AutoCloseable {
        private final EGL10 egl;
        private final EGLDisplay display;
        private final EGLSurface surface;
        private final EGLContext context;
        private final EGLDisplay previousDisplay;
        private final EGLSurface previousDrawSurface;
        private final EGLSurface previousReadSurface;
        private final EGLContext previousContext;

        private TemporaryEglContext(EGL10 egl, EGLDisplay display, EGLSurface surface, EGLContext context,
                                    EGLDisplay previousDisplay, EGLSurface previousDrawSurface,
                                    EGLSurface previousReadSurface, EGLContext previousContext) {
            this.egl = egl;
            this.display = display;
            this.surface = surface;
            this.context = context;
            this.previousDisplay = previousDisplay;
            this.previousDrawSurface = previousDrawSurface;
            this.previousReadSurface = previousReadSurface;
            this.previousContext = previousContext;
        }

        static TemporaryEglContext create() {
            EGL10 egl = (EGL10) EGLContext.getEGL();
            EGLDisplay previousDisplay = egl.eglGetCurrentDisplay();
            EGLSurface previousDrawSurface = egl.eglGetCurrentSurface(EGL10.EGL_DRAW);
            EGLSurface previousReadSurface = egl.eglGetCurrentSurface(EGL10.EGL_READ);
            EGLContext previousContext = egl.eglGetCurrentContext();

            EGLDisplay display = egl.eglGetDisplay(EGL10.EGL_DEFAULT_DISPLAY);
            if (display == EGL10.EGL_NO_DISPLAY)
                throw new IllegalStateException("Unable to get EGL display.");

            int[] version = new int[2];
            if (!egl.eglInitialize(display, version))
                throw new IllegalStateException("Unable to initialize EGL.");

            EGLConfig config = chooseConfig(egl, display);
            EGLSurface surface = createSurface(egl, display, config);
            EGLContext context = egl.eglCreateContext(display, config, EGL10.EGL_NO_CONTEXT, new int[]{EGL10.EGL_NONE});
            if (context == EGL10.EGL_NO_CONTEXT) {
                egl.eglDestroySurface(display, surface);
                egl.eglTerminate(display);
                throw new IllegalStateException("Unable to create EGL context.");
            }

            if (!egl.eglMakeCurrent(display, surface, surface, context)) {
                egl.eglDestroyContext(display, context);
                egl.eglDestroySurface(display, surface);
                egl.eglTerminate(display);
                throw new IllegalStateException("Unable to make temporary EGL context current.");
            }

            return new TemporaryEglContext(egl, display, surface, context, previousDisplay,
                    previousDrawSurface, previousReadSurface, previousContext);
        }

        private static EGLConfig chooseConfig(EGL10 egl, EGLDisplay display) {
            int[] configAttributes = {
                    EGL10.EGL_SURFACE_TYPE, EGL10.EGL_PBUFFER_BIT,
                    EGL10.EGL_RENDERABLE_TYPE, 1,
                    EGL10.EGL_RED_SIZE, 5,
                    EGL10.EGL_GREEN_SIZE, 6,
                    EGL10.EGL_BLUE_SIZE, 5,
                    EGL10.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] configCount = new int[1];
            if (!egl.eglChooseConfig(display, configAttributes, configs, configs.length, configCount)
                    || configCount[0] == 0) {
                throw new IllegalStateException("Unable to choose EGL config.");
            }
            return configs[0];
        }

        private static EGLSurface createSurface(EGL10 egl, EGLDisplay display, EGLConfig config) {
            int[] surfaceAttributes = {
                    EGL10.EGL_WIDTH, 1,
                    EGL10.EGL_HEIGHT, 1,
                    EGL10.EGL_NONE
            };
            EGLSurface surface = egl.eglCreatePbufferSurface(display, config, surfaceAttributes);
            if (surface == EGL10.EGL_NO_SURFACE)
                throw new IllegalStateException("Unable to create EGL pbuffer surface.");

            return surface;
        }

        @Override
        public void close() {
            if (previousDisplay != EGL10.EGL_NO_DISPLAY && previousContext != EGL10.EGL_NO_CONTEXT) {
                egl.eglMakeCurrent(previousDisplay, previousDrawSurface, previousReadSurface, previousContext);
            } else {
                egl.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT);
            }
            egl.eglDestroyContext(display, context);
            egl.eglDestroySurface(display, surface);
            egl.eglTerminate(display);
        }
    }
}
