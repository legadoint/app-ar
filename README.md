# Xadrez no chão

App Android de xadrez em realidade aumentada. O celular acha o piso com o ARCore, o tabuleiro 3D fica preso no chão, e as peças se movem pela voz em português ("e2 para e4", "cavalo f3", "roque").

## Como está dividido

- `android/`: o app instalado. Cuida da câmera, do AR (ARCore), do desenho 3D, do microfone e da voz que fala as jogadas. Muda pouco.
- `web/`: o jogo em si. Regras, entendimento das frases, botões, cores e formato das peças. Toda vez que o app abre, ele confere `web/version.json` aqui no GitHub e baixa os arquivos se a versão for mais nova.

Por isso uma mudança em `web/` chega no celular sem reinstalar: basta aumentar o número em `web/version.json`, e na próxima vez que o app abrir ele baixa a versão nova. Se estiver sem internet, ele usa a última versão baixada, ou a que veio junto do APK.

Mudança em `android/` gera um APK novo, que precisa ser instalado por cima.

## Atualizações precisam do repositório público

O app baixa os arquivos de `raw.githubusercontent.com`, que só funciona com o repositório público. Enquanto ele estiver privado, o app abre normalmente com a versão que veio no APK, mas não recebe atualizações.

Para deixar público: no GitHub, abra o repositório, vá em **Settings**, role até **Danger Zone** e use **Change visibility > Make public**.

## O APK

Cada mudança em `android/` gera o APK automaticamente pelo GitHub Actions, e ele aparece em **Releases > Xadrez no chão (app)** como `xadrez-no-chao.apk`.

O APK é assinado com uma chave de teste fixa (`android/app/debug.keystore`, senha `android`), para que uma versão nova instale por cima da antiga. É só para testes, não para a Play Store.

## Instalar no celular (uma vez)

1. No celular, abra a página do APK em Releases e baixe `xadrez-no-chao.apk`.
2. Toque no arquivo baixado. O Android vai pedir para permitir instalar apps desta fonte: toque em **Configurações**, ligue **Permitir desta fonte** e volte.
3. Toque em **Instalar**.
4. Abra o app e libere a câmera e o microfone. Se o Android pedir para instalar o **Google Play Services para RA**, instale. Ele é o ARCore.

## Requisitos

- Android 8 ou mais novo, com suporte ao ARCore.
- Internet na primeira abertura depois de cada atualização.
