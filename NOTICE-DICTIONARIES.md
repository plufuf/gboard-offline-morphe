# Third-party dictionary notices

Gboard Offline includes two XZ-compressed AOSP binary dictionaries derived from the word lists distributed by [GPLaider/keliboard-dictionaries](https://github.com/GPLaider/keliboard-dictionaries), snapshot commit `055ac0eaa9864297e8da04c32759a68c3ea18bcf`, which mirrors [Helium314/aosp-dictionaries](https://codeberg.org/Helium314/aosp-dictionaries) at commit `ff0cd52be8d9530200fefe8b296c53d4f662091e`.

- `main_ru_d3.dict`: Russian, derived from `main_ru__experimental.dict`; source lists from the Leipzig Corpora Collection, CC BY 4.0.
- `main_kk_d3.dict`: Kazakh, derived from `main_kk__experimental.dict`; source lists from the Leipzig Corpora Collection, CC BY 4.0.

The upstream dictionary source notes identify the source lists as licensed under the Creative Commons Attribution 4.0 International License. The binary dictionaries are generated using the AOSP dictionary format/tooling, renamed for Gboard's Delight resource catalog and compressed with XZ for inclusion as Android raw resources. Original binary SHA-256 values are pinned and verified in GitHub Actions before every build.

Attribution and license text:
- Leipzig Corpora Collection: https://wortschatz.uni-leipzig.de/en/download/
- CC BY 4.0: https://creativecommons.org/licenses/by/4.0/
- Dictionary catalog and source notes: https://github.com/GPLaider/keliboard-dictionaries

No Google proprietary language-model weights are redistributed by these dictionary files.
