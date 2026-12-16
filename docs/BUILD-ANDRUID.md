# Como buildar este projeto (X FILE MANAGER / MP Manager)

Esta copia ja vem com as correcoes necessarias para compilar fora do aparelho.

## O que foi corrigido em relacao ao ZIP original

1. **APIs ocultas -> API publica**
   `app/src/main/java/io/github/abdurazaaqmohammed/feature/system/shell/DebianRootfsManager.java`
   usava `Os.rmdir()` e `Os.unlink()`, que **nao existem** no SDK publico do Android
   (nem em android-36, nem em 37.0/37.1/37.2). Trocados por `Os.remove()`, que e publica
   e tem a mesma semantica nos dois casos (remove arquivo ou diretorio vazio).

2. **Resources de framework**
   Os 14 APKs de framework (`app/src/main/res/raw/android_23.apk` ... `android_36.apk`)
   nao vieram no ZIP original e sao referenciados por `R.raw.*`. Eles foram baixados do
   upstream https://github.com/AbdurazaaqMohammed/MP-Manager e estao nesta copia.

## Toolchain usada (referencia)

- JDK 21 (Temurin) — o Gradle 9.4.1 exige Java 21
- Android SDK: plataformas 37.0/37.1/37.2, build-tools 37.0.0
- NDK 29.0.14206865, CMake 3.22.1 (build nativo em app/src/main/cpp + tools/build-mpio.py)
- Gradle 9.4.1 (wrapper do proprio projeto), AGP 9.2.1, Kotlin 2.4.20

## Comandos

```bash
export ANDROID_HOME=/caminho/do/android-sdk
export JAVA_HOME=/caminho/do/jdk-21
export PATH="$JAVA_HOME/bin:$PATH"
cd MP-Manager-main

# debug
./gradlew assembleFullDebug --no-daemon --max-workers=2

# release (gera app-full-release-unsigned.apk, sem assinatura)
./gradlew assembleFullRelease --no-daemon --max-workers=2

# se faltar memoria no build, diminua o heap:
#   -Dorg.gradle.jvmargs="-Xmx1800m -XX:MaxMetaspaceSize=512m" -Dorg.gradle.parallel=false
```

Saidas:
- debug:   `app/build/outputs/apk/full/debug/`
- release: `app/build/outputs/apk/full/release/`

## Assinatura

O `app/release.keystore` existe, mas a senha nao esta no projeto: ela vem das variaveis
`RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD` (ou
`KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`). Sem elas, o `signingConfigs.release`
fica vazio e o AGP gera o APK **sem assinatura**.

Para assinar com a chave do projeto:
```bash
export RELEASE_STORE_PASSWORD=... RELEASE_KEY_ALIAS=... RELEASE_KEY_PASSWORD=...
./gradlew assembleFullRelease --no-daemon
```

O APK usado no build desta entrega foi assinado com uma chave local temporaria
(`CN=MP Manager Local Build`), entao **nao** atualiza por cima de um app assinado com a
chave original do projeto.

## Projeto original

O projeto que voce enviou (o ZIP) esta intacto em /workspace/projects/MP-Manager-main e nao
foi alterado por esta entrega.
