# Сборка

Нужно:

- Android Studio (или JDK 17 и Android SDK 36)
- NDK 27 и CMake 3.22.1 (ставятся через SDK Manager)
- Python 3.13: он нужен при сборке, чтобы установить yt-dlp

Откройте папку в Android Studio и нажмите Run. Из консоли:

```
./gradlew assembleDebug
```

APK окажется в `app/build/outputs/apk/debug/`.

## Если у вас другой Python

Версия Python в приложении должна совпадать с установленной на компьютере. Укажите свою в `gradle.properties`:

```
offlinetube.python=3.12
```

Если Gradle не находит Python сам:

```
offlinetube.buildPython=C:/Python313/python.exe
```

## Подписанный релиз

Положите в корень проекта `keystore.properties`:

```
storeFile=C:/путь/к/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Затем `./gradlew assembleRelease`. Без этого файла релиз подписывается debug-ключом.

## Откуда что берётся

- **yt-dlp** ставится через pip при сборке. В приложении его можно обновить кнопкой в настройках.
- **ffmpeg** лежит в `app/src/main/jniLibs/` (`libffmpeg.so` и `libffmpeg.zip.so`).
- **libqjs.so** собирается из исходников (`app/src/main/cpp`). Нужен только для скачивания с cookies. Если сборка не находит нужную цель, положите готовый `libqjs.so` в `app/src/main/jniLibs/arm64-v8a/`, тогда сборка из исходников пропустится.
