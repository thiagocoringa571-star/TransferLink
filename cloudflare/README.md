# TransferLink — Cloudflare relay (fase inicial)

Este serviço é o intermediário para aparelhos em redes diferentes. O celular antigo acessará uma página web; não precisa instalar o TransferLink.

## Recursos previstos nesta primeira base

- Criação de sessão temporária com dois tokens separados (envio e recebimento).
- Upload de arquivos já criptografados pelo cliente para um bucket R2 privado.
- Consulta da lista de arquivos e download autenticado pelo aparelho receptor.
- Expiração automática da sessão em duas horas.
- Exclusão dos arquivos ao finalizar a sessão.
- O Worker não recebe a chave de descriptografia; a criptografia ponta a ponta será implementada nos clientes.

## Recursos Cloudflare necessários

1. Criar um namespace Workers KV para sessões.
2. Criar um bucket R2 privado chamado `transferlink-temporary`.
3. Copiar o ID do namespace KV para `wrangler.toml`, substituindo `REPLACE_WITH_KV_NAMESPACE_ID`.
4. Conferir o nome do bucket em `wrangler.toml`.
5. Definir `PUBLIC_BASE_URL` com a URL real do Worker depois do primeiro deploy.

## Deploy pelo GitHub Actions

No repositório GitHub, cadastrar em **Settings → Secrets and variables → Actions** os secrets:

- `CLOUDFLARE_ACCOUNT_ID`
- `CLOUDFLARE_API_TOKEN`

O token deve ter somente as permissões necessárias para editar Workers e acessar os recursos vinculados. Nunca coloque o token no código, em commits ou nesta conversa.

Depois, executar o workflow **Deploy TransferLink Cloudflare Worker**. O deploy ainda depende do ID KV real e da criação do bucket.

## API inicial

- `POST /api/sessions`: cria sessão; retorna ID, tokens e link temporário.
- `POST /api/sessions/{id}/upload`: recebe um arquivo cifrado; requer token do remetente no Bearer.
- `GET /api/sessions/{id}/status`: lista arquivos; requer token do receptor.
- `GET /api/sessions/{id}/download/{fileId}`: entrega arquivo cifrado; requer token do receptor.
- `POST /api/sessions/{id}/finish`: remove os arquivos e a sessão; requer token do receptor.

Limite inicial por arquivo: 100 MB; máximo de 100 arquivos por sessão. Esses limites serão revistos após testes reais.

## Segurança e estado

Esta é a base de infraestrutura, não uma transferência pronta para uso. Ainda faltam a tela web de seleção/criptografia no aparelho antigo, a integração do app Android para criar e receber sessões, validação de integridade, testes de expiração e deploy com recursos reais. Não usar com dados pessoais até essas etapas serem concluídas e testadas.
