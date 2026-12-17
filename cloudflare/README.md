# TransferLink — sinalização WebRTC sem R2 (fase de desenvolvimento)

O objetivo desta arquitetura é permitir que o Android antigo abra um link no navegador e envie arquivos para o Android receptor, que terá o aplicativo TransferLink instalado. O Worker coordena a conexão; os bytes dos arquivos devem trafegar pelo canal WebRTC entre os aparelhos, sem serem gravados no KV ou no R2.

## Infraestrutura nesta branch

- Workers KV: namespace `TRANSFERLINK_SESSIONS`, binding `SESSIONS`.
- Worker: cria sessões temporárias e troca descrições SDP e candidatos ICE.
- Assets estáticos: página `public/send.html` para o navegador do aparelho antigo.
- R2: removido desta configuração; não é necessário para a sinalização desta fase.
- Expiração de sessão: duas horas.

## Limitações importantes

Esta branch ainda NÃO está pronta para transferir dados reais. O aplicativo Android receptor ainda precisa ser integrado ao protocolo WebRTC para:
1. Criar a sessão e mostrar o link/QR e o token do receptor.
2. Criar o canal de dados confiável e negociar a oferta SDP.
3. Trocar candidatos ICE com o Worker.
4. Receber mensagens de metadados e blocos binários, reconstruir os arquivos e gravá-los por meio do seletor/SAF do Android.
5. Validar tamanho e hash dos arquivos e permitir ao usuário confirmar a gravação.

A página web do remetente espera que o receptor crie um canal de dados WebRTC. O protocolo de mensagens esperado é:
- JSON `{"type":"file-start","name":"…","size":123,"mime":"…"}`
- blocos binários em sequência, de até 16 KiB;
- JSON `{"type":"file-end","name":"…","size":123}`.

O WebRTC usa DTLS para proteger o canal de dados em trânsito. Isso não substitui validação de integridade do arquivo nem a proteção local dos dados no aparelho. O Worker armazena apenas sinalização e hashes dos tokens, nunca o conteúdo dos arquivos.

## Redes diferentes e custo

A configuração inicial usa STUN público para tentar conexão direta. STUN não retransmite arquivos. Algumas redes móveis, NATs ou firewalls podem impedir a conexão direta; nesses casos seria necessário um serviço TURN, que pode gerar custos ou exigir uma franquia externa. Portanto, a transferência entre redes diferentes ainda não está garantida em todas as operadoras e Wi-Fi.

Não habilite cobrança do R2 para esta arquitetura. A meta desta fase é manter a sinalização dentro do KV e transferir os dados diretamente sempre que a rede permitir.

## Deploy

Secrets necessários no GitHub Actions:
- `CLOUDFLARE_ACCOUNT_ID`
- `CLOUDFLARE_API_TOKEN`

O Worker usa a URL de origem recebida na requisição para gerar o link de envio; não é necessário fixar antecipadamente `PUBLIC_BASE_URL`.

## Endpoints de sinalização

- `POST /api/sessions`: cria sessão; retorna `sessionId`, `receiverToken` e `senderUrl`.
- `POST /api/sessions/{id}/offer`: oferta SDP enviada pelo receptor.
- `POST /api/sessions/{id}/answer`: resposta SDP enviada pelo remetente.
- `POST /api/sessions/{id}/candidate`: publica candidato ICE do papel autenticado.
- `GET /api/sessions/{id}/signals`: consulta SDP e candidatos do outro aparelho.
- `POST /api/sessions/{id}/close`: encerra a sessão.

## Segurança

- Tokens aleatórios separados para remetente e receptor; somente hashes são persistidos.
- Links de envio são temporários e contêm o token do remetente.
- A página web não envia o conteúdo do arquivo ao Worker.
- O cofre privado Android permanece separado e não deve importar senhas bancárias, sessões ou dados internos de outros aplicativos.
- Não usar com dados pessoais até que o receptor Android seja implementado e os testes ponta a ponta sejam concluídos.
