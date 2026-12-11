# PRoot Android incluído no X FILE MANAGER

O APK contém os pacotes de runtime por ABI em `app/src/main/assets/proot-android/`. Eles foram obtidos do projeto [green-green-avk/build-proot-android](https://github.com/green-green-avk/build-proot-android), no commit `01f83b8841358450c78333d1b33ab30d4943bec4` de 23 de junho de 2023.

O pacote contém PRoot `v0.15_release` e Talloc `2.1.14`, que o script upstream compila estaticamente no binário PRoot. Os arquivos-fonte originais estão arquivados em `sources/`. A extração de `PROOT-COPYING.txt` veio do arquivo PRoot. `TALLOC-COPYING.txt` contém o texto completo de LGPL-3.0; os cabeçalhos de Talloc concedem LGPL versão 3 ou posterior. Os scripts do projeto Android conservam `build-scripts/LICENSE-MIT.txt`.

| ABI do Android | SHA-256 do pacote |
| --- | --- |
| `arm64-v8a` | `9629eb30cdf86e95c6ba681f8ab89c6fdaa9eca093d5577163513c99af5ca281` |
| `armeabi-v7a` | `3b91c7200adf60c5a61707cf1c7540f3fd16cc97357bb17fea3f4b38819142cb` |
| `x86` | `9b2993cf55b9661b192f2d67fff3e0e17f5cf1b018a3b3003bbdc974259a84ed` |
| `x86_64` | `f7ecbd4ee1041eefc2d843aa9c080a583fd6c3bb010b3bb7b7522ba05e06bf95` |

Os pacotes usam a extensão `.tgz` (mesmo conteúdo de `.tar.gz`), porque o build do Android descompacta e renomeia assets `.gz`.

Os hashes também estão em `app/src/main/assets/proot-android/SHA256SUMS`. O app os verifica antes de extrair os executáveis. Os binários PRoot estão sob GPL-2.0. Talloc está sob LGPL-3.0-or-later. Os textos completos das licenças estão em `sources/` e em `app/src/main/assets/` para consulta no app.

Os scripts de build foram preservados como referência, junto à configuração original de NDK. Eles não são executados pelo Gradle. A fonte do PRoot e do Talloc, os scripts e as licenças acompanham este repositório para permitir inspeção e reconstrução do runtime.
