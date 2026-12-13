{
  description = "Grieg - A modern Subsonic music player";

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
    flake-utils.lib.eachSystem [ "x86_64-linux" ] (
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
        jdk = pkgs.jdk21;

        runtimeLibs = with pkgs; [
          libGL
          mesa
          fontconfig
          freetype

          libx11
          libxext
          libxi
          libxrender
          libxtst
          libxrandr
          libxcursor

          wayland
          libxkbcommon
          vlc

          stdenv.cc.cc.lib
          alsa-lib
          libpulseaudio
        ];

        grieg = pkgs.stdenvNoCC.mkDerivation {
          pname = "grieg";
          version = "1.1.1";

          src = pkgs.fetchurl {
            url = "https://github.com/johron/grieg/releases/download/1.1.1/grieg-linux-x86_64.jar";
            hash = "sha256-6pa1wNbgYo0GV1HEFxYjavZvY5tF5YHef4b40QFyTlA=";
          };

          dontUnpack = true;

          nativeBuildInputs = [
            pkgs.makeWrapper
          ];

          installPhase = ''
            runHook preInstall

            mkdir -p $out/bin
            mkdir -p $out/share/grieg

            cp $src $out/share/grieg/grieg.jar

            # Desktop launchers do not inherit shell-only environment variables.
            # AWT needs this for resize events under non-reparenting WMs (e.g. Hyprland).
            makeWrapper ${jdk}/bin/java $out/bin/grieg \
              --set-default _JAVA_AWT_WM_NONREPARENTING 1 \
              --add-flags "-Djna.library.path=${pkgs.lib.makeLibraryPath [ pkgs.vlc ]}" \
              --add-flags "-jar $out/share/grieg/grieg.jar" \
              --prefix LD_LIBRARY_PATH : "${pkgs.lib.makeLibraryPath runtimeLibs}" \
              --prefix PATH : "${pkgs.lib.makeBinPath [ pkgs.vlc ]}"

            mkdir -p $out/share/applications
            install -Dm644 ${./assets/grieg-desktop.svg} $out/share/icons/hicolor/scalable/apps/grieg.svg

            cat > $out/share/applications/github.johron.grieg.desktop <<EOF
            [Desktop Entry]
            Name=Grieg
            Comment=A modern Subsonic music player
            Exec=$out/bin/grieg
            Icon=grieg
            StartupWMClass=github.johron.grieg
            Terminal=false
            Type=Application
            Categories=AudioVideo;Audio;Player;
            EOF

            runHook postInstall
          '';

          meta = {
            description = "A modern Subsonic music player";
            homepage = "https://github.com/johron/grieg";
            mainProgram = "grieg";
            platforms = [ "x86_64-linux" ];
          };
        };

      in
      {
        # Nix distribution
        packages = {
          default = grieg;
          grieg = grieg;
        };

        # nix run
        apps.default = {
          type = "app";
          program = "${grieg}/bin/grieg";
        };

        # Development environment
        devShells.default = pkgs.mkShell {
          buildInputs = [
            jdk
            pkgs.gradle
            pkgs.kotlin
            androidSdk
            pkgs.android-tools
            pkgs.vlc
          ]
          ++ runtimeLibs;

          JAVA_HOME = "${jdk.home}";
          ANDROID_HOME = "${androidSdk}/libexec/android-sdk";
          ANDROID_SDK_ROOT = "${androidSdk}/libexec/android-sdk";

          LD_LIBRARY_PATH = pkgs.lib.makeLibraryPath runtimeLibs;

          shellHook = ''
            export PATH="$ANDROID_HOME/platform-tools:$PATH"
            echo "Grieg Dev Environment Loaded"
            echo "JAVA_HOME: $JAVA_HOME"
            echo "ANDROID_HOME: $ANDROID_HOME"
          '';
        };
      }
    );
}
