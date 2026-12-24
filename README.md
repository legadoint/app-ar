# Xadrez no chão

App Android de xadrez em realidade aumentada. O tabuleiro 3D fica preso no chão e as peças se movem pela voz em português ("e2 para e4", "cavalo f3", "roque").

Não usa ARCore, então funciona em celulares sem suporte a ele (como o Galaxy A17). Ao tocar em Colocar aqui, o app guarda os detalhes do piso naquele trecho e segue eles pela câmera (OpenCV), junto com o giroscópio. Funciona melhor em piso com desenho, como taco, ladrilho ou tapete. Em piso liso, o tabuleiro só gira com o celular e acompanha você se andar.

## A folha com códigos

Para o tabuleiro ficar firme no chão, imprima `folha/folha-xadrez-no-chao.pdf` (A4, tamanho real) e deite no chão. O app reconhece os seis códigos e prende o tabuleiro em cima da folha, com as brancas do lado de baixo dela. Quando a folha sai da tela, ele continua seguindo o piso perto dela.

## Visualizador de modelos 3D

Na tela inicial, **Ver modelos 3D** mostra um modelo em cima da folha. Um dedo arrasta, dois dedos giram e mudam o tamanho.

- **Lista de modelos:** vem de `modelos/lista.json`. Para pôr um modelo novo, coloque o `.glb` em `modelos/` e uma linha na lista. Não precisa reinstalar o app.
- **Do celular:** o botão Abrir do celular abre um `.glb` salvo no aparelho.
- **Formatos:** `.glb` (glTF 2.0), com textura de cor, esqueleto e animações. Modelos com compressão Draco ou meshopt, ou em FBX e OBJ, passam antes por `tools/preparar-modelo.sh`.
- **Limites que vão bem no A17:** arquivo de até uns 30 MB, até 150 mil triângulos, texturas até 2048 px (maiores são reduzidas). Com animação de esqueleto, até uns 50 mil vértices fica suave.

## Como está dividido

- `android/`: o app instalado. Cuida da câmera, do rastreamento do piso (OpenCV + giroscópio), do desenho 3D, do microfone e da voz que fala as jogadas. Muda pouco.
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
4. Abra o app e libere a câmera e o microfone.

Se o arquivo baixar com o final `.bin` (acontece ao baixar pelo app do Claude), renomeie para `.apk` antes de tocar nele.

## Requisitos

- Android 8 ou mais novo, processador de 64 bits (arm64), câmera traseira e giroscópio.
- Internet na primeira abertura depois de cada atualização.
