# Two Phones (Android App)

**Two Phones** is an interactive Android application developed in Kotlin with Jetpack Compose & XML views. 

## Project Overview
- **Package Name:** `com.igino.twophones`
- **Minimum SDK:** Configured in `build.gradle.kts`
- **Target/Compile SDK:** Latest Android SDK standards with Android Gradle Plugin (AGP)

## Key Features & Structure
- **MainActivity.kt:** Central activity managing core UI flows and interactions.
- **Resources:** Contains custom drawables (chess pieces) and standard mipmaps/values.
- **Games:** Chess (single player vs AI, same-screen, Bluetooth/LAN) and Battleship (Navi).
- **Tests:** Includes unit (`src/test`) and instrumented (`src/androidTest`) test suites.

## Getting Started
1. Open the project in **Android Studio**.
2. Sync the project with Gradle files (`File > Sync Project with Gradle Files`).
3. Connect an Android device or start an emulator and run the `:app` module.


## Chess piece images

Wooden Staunton piece renders by [clarkerubber/Staunton-Pieces](https://github.com/clarkerubber/Staunton-Pieces/tree/master/Renders/Wood/MaxRes), MIT License (Copyright (c) 2014 clarkerubber).
