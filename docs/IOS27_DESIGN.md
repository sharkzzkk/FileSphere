# FileSphere – design iOS 27 (Liquid Glass refinado)

Base: tokens `ios27_*` + `liquid_glass_*` (values / values-night). Os drawables
`bg_liquid_glass_*` mantiveram os nomes, então todas as telas herdam o visual.

- **Material em camadas**: rim especular → corpo translúcido → "lens" no topo → caustic inferior; raios concêntricos 28/36/38dp.
- **Tema**: paleta de sistema iOS (azul #007AFF/#0A84FF, verde, vermelho…), superfícies agrupadas, aurora no fundo da janela.
- **Movimento**: push/pop com parallax (`anim/ios27_push_*`), diálogo com zoom 1.12→1 + spring, sheet subindo, menus crescendo do canto, lista entrando em cascata (`ios27_layout_list`), "squish" ao tocar (`animator/ios27_press_scale*`), indicador de abas elástico.
- **Componentes**: botões capsule (prominent/tinted/glass), cards, campos preenchidos sem borda, TabLayout estilo segmented, chips, MaterialSwitch verde iOS, toolbar centralizada, alertas centralizados.
- **Telas**: principal (barra superior e dock flutuantes), linhas de arquivo, menu de arquivo, grade de ferramentas, editor (barra glass, card arredondado com clip, painel de busca glass, gaveta de abas).
- **Editor de código**: cores TextMate (dark/light) estilo Xcode, calha plana, cursor azul iOS, popup de autocomplete glass (`Ios27EditorChrome`).
- **Barra de símbolos**: sheet glass com rim e grabber iOS, teclas "key cap" com squish (`IosKeyCap`).

Notas: SF Pro não pode ser embarcada (licença Apple); usa-se a fonte do sistema. Blur real do fundo só existe em janelas (diálogos, API 31+); nas barras o efeito é simulado por camadas. Não foi possível compilar aqui (sem SDK/rede): rode `./gradlew :app:assembleFullDebug`.
