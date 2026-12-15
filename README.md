# BreSys Portfólio

O BreSys é um app Android de organização pessoal que reúne hábitos, hidratação,
tarefas e registros do dia em uma linha do tempo. Eu desenvolvi o projeto em
Kotlin com Jetpack Compose e Room. Esta edição começa com uma base vazia para
você experimentar o app com seus próprios registros de teste.

## Para experimentar

1. Abra a tela **Hoje** e registre um copo de água.
2. Abra a **Linha do tempo** para ver o registro do dia.
3. Explore o cadastro de tarefas, o timer de foco e os lançamentos manuais de
   receitas e despesas. Use valores fictícios se quiser testar finanças.

A persistência é local e a sincronização com o Supabase fica desativada nesta
edição. A consulta de clima usa Open-Meteo se você pesquisar uma cidade. A
transcrição usa o serviço de voz do Android e pode depender de internet.

## Como executar

Use JDK 17 e Android SDK 36. Abra a raiz no Android Studio e execute a configuração
`app` em um emulador ou dispositivo com Android 8.0 (API 26) ou superior.
Para gerar o APK de depuração e rodar os testes unitários pelo terminal:

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

No Windows, use `gradlew.bat :app:assembleDebug :app:testDebugUnitTest`.
O APK fica em `app/build/outputs/apk/debug/app-debug.apk`.

## Por onde começar no código

- [`feature`](app/src/main/kotlin/com/saker/bresys/feature) reúne telas Compose e ViewModels por funcionalidade.
- [`core/data`](app/src/main/kotlin/com/saker/bresys/core/data) reúne o banco Room e os repositórios locais.
- [`core/voice`](app/src/main/kotlin/com/saker/bresys/core/voice) contém a gramática em português para interpretar os registros por voz. A interface pede confirmação antes de salvar.
- [`app/src/test`](app/src/test) reúne os testes unitários de regras de negócio, repositórios e ViewModels.
