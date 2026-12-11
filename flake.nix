{
  description = "Kotlin Multiplatform (KMP) Development Environment";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    flake-utils.url = "github:numtide/flake-utils";
  };

  outputs =
    {
      self,
      nixpkgs,
      flake-utils,
    }:
    flake-utils.lib.eachDefaultSystem (
      system:
      let
        pkgs = import nixpkgs {
          inherit system;
          config = {
            allowUnfree = true;
            android_sdk.accept_license = true;
          };
        };

        androidComposition = pkgs.androidenv.composeAndroidPackages {
          buildToolsVersions = [
            "34.0.0"
            "35.0.0"
          ];
          platformVersions = [
            "34"
            "35"
          ];
          abiVersions = [
            "arm64-v8a"
            "x86_64"
          ];
          includeNDK = false;
          includeEmulator = false;
        };

        androidSdk = androidComposition.androidsdk;
        # Note: Your build used JDK 21; switch to pkgs.jdk21 if your project requires it
        jdk = pkgs.jdk21;

        # Libraries required by Compose Desktop / Skiko and AWT/Swing
        runtimeLibs = with pkgs; [
          libGL
          mesa
          fontconfig
          freetype
          xorg.libX11
          xorg.libXext
          xorg.libXi
          xorg.libXrender
          xorg.libXtst
          xorg.libXrandr
          xorg.libXcursor
          wayland
          libxkbcommon
          vlc
        ];
      in
      {
        devShells.default = pkgs.mkShell {
          buildInputs = [
            jdk
            pkgs.gradle
            pkgs.kotlin
            androidSdk
            pkgs.android-tools
            pkgs.vlc
          ] ++ runtimeLibs;

          JAVA_HOME = "${jdk.home}";
          ANDROID_HOME = "${androidSdk}/libexec/android-sdk";
          ANDROID_SDK_ROOT = "${androidSdk}/libexec/android-sdk";

          LD_LIBRARY_PATH = pkgs.lib.makeLibraryPath runtimeLibs;

          GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${androidSdk}/libexec/android-sdk/build-tools/35.0.0/aapt2";

          shellHook = ''
            export PATH="$ANDROID_HOME/platform-tools:$PATH"
            echo "KMP Dev Environment Loaded"
            echo "JAVA_HOME: $JAVA_HOME"
            echo "ANDROID_HOME: $ANDROID_HOME"
          '';
        };
      }
    );
}
