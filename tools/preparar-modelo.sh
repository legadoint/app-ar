#!/usr/bin/env bash
# Converte um modelo para um .glb que o app abre: tira compressão (Draco, meshopt),
# junta vértices repetidos e reduz texturas para no máximo 2048 px.
# Uso: tools/preparar-modelo.sh entrada.(glb|gltf|obj|fbx) modelos/saida.glb
set -euo pipefail
in="$1"; out="$2"
tmp="$(mktemp -d)"
case "${in,,}" in
  *.fbx) npx --yes fbx2gltf -i "$in" -o "$tmp/m" -b; in="$tmp/m.glb" ;;
  *.obj) npx --yes obj2gltf -i "$in" -o "$tmp/m.glb"; in="$tmp/m.glb" ;;
esac
npx --yes @gltf-transform/cli copy "$in" "$tmp/a.glb"
npx --yes @gltf-transform/cli dedup "$tmp/a.glb" "$tmp/b.glb"
npx --yes @gltf-transform/cli resize "$tmp/b.glb" "$out" --width 2048 --height 2048
rm -rf "$tmp"
ls -la "$out"
