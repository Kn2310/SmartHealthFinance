# Runbook — Billing na Stripe, só sandbox (M12, Parte C)

Referência: ADR-0047 (provedor de billing), ADR-0045 (modelo), ADR-0046 (módulo e API), ADR-0044 (staging).

Objetivo: validar, com a Stripe em **modo de teste** e **só dados fictícios**, o que os testes automáticos não
alcançam: o checkout hospedado, os cartões de teste, os webhooks reais e o ciclo de cobrança com os *test clocks*.

Tudo aqui é **seu**: a conta, as chaves e a Stripe CLI. O repositório não tem nenhuma chave, nem de teste. O app nunca
recebe número de cartão, CVV, dados bancários, CPF nem endereço: o cartão é digitado só nas páginas da Stripe.

> **Regras**
> - Só modo de teste. A API **recusa subir** com uma chave que não comece por `sk_test_` ou `rk_test_`, e rejeita
>   (400) qualquer webhook com `livemode = true`.
> - As chaves vivem só no `backend/.env` local (ignorado pelo Git). Nunca em arquivo versionado, chat, ticket, log ou
>   CI. Antes de qualquer commit, rode `git status` e confirme que o `.env` não aparece.
> - Os resultados que você me mandar levam só códigos, estados e contagens. Nada de chave, `whsec_`, corpo de webhook
>   nem e-mail de cliente.

## 0. Antes de começar

- Ambiente local no ar (Postgres, Redis, RabbitMQ, Keycloak) e `backend/.env` preenchido, como em `keycloak.md`.
- Usuários sintéticos `ana` e `bruno` no `backend/.env` (`SHF_DEV_ANA_*`, `SHF_DEV_BRUNO_*`).
- [Stripe CLI](https://docs.stripe.com/stripe-cli) instalada (`stripe --version`).
- O frontend ainda **não** tem as telas de plano (Parte D). Os passos usam `curl` contra a API (exemplos no passo 7).

## 1. Criar a conta Stripe em modo de teste

1. Crie a conta em <https://dashboard.stripe.com/register> (país: Brasil). Não é preciso ativar a conta para receber
   pagamentos reais: o sandbox funciona sem isso.
2. No Dashboard, deixe ligado o **modo de teste** (ou o *sandbox*, conforme a versão do painel). O seletor fica no
   canto superior e o painel mostra uma faixa de teste. Tudo o que você criar a partir daqui só existe no teste.
3. Moeda e país da conta: BRL.

## 2. Chave restrita `rk_test_`

1. Developers → API keys → **Create restricted key** (ainda em modo de teste).
2. Nome: `shf-local`. Permissões (ADR-0047 §3), cada recurso com o nível indicado e **nada além disso**:

   | Recurso | Nível |
   |---|---|
   | Checkout Sessions | Escrita |
   | Customers | Escrita |
   | Subscriptions | Escrita |
   | Subscription Schedules | Escrita |
   | Customer portal (Billing Portal Sessions) | Escrita |
   | Prices | Leitura |
   | Invoices | Leitura |
   | Events | Leitura |

3. Crie e copie o valor (`rk_test_...`). Ele aparece uma vez. Guarde no gerenciador de senhas até o passo 5.
4. Se uma chamada falhar com `403` por permissão, o log da API mostra só `operation=<nome> status=403`: acrescente a
   permissão que faltar e anote qual foi, para eu ajustar este roteiro.

## 3. Os dois Prices mensais em BRL

1. Product catalog → **Add product**, duas vezes, ambos com **preço recorrente, mensal, BRL**:

   | Produto | Preço mensal |
   |---|---|
   | Smart Health Finance Plus | R$ 29,90 |
   | Smart Health Finance Pro | R$ 79,90 |

2. Copie o id de cada Price (`price_...`): `STRIPE_PRICE_PLUS` e `STRIPE_PRICE_PRO`.
3. Os valores **precisam** bater com o catálogo `plans-v1` (`backend/src/main/resources/monetization/plans-v1.json`).
   Se divergirem em valor, moeda ou intervalo, o checkout e a troca de plano respondem `503 BILLING_UNAVAILABLE`, e a
   API registra o erro e a métrica `shf_billing_prices_mismatch_total`. É o comportamento esperado: o app nunca cobra
   um preço diferente do catálogo.

## 4. Novas tentativas de cobrança e portal

1. Settings → Billing → **Subscriptions and emails** (ou *Revenue recovery*, conforme o painel) → falhas de pagamento:
   - novas tentativas (*Smart Retries* ou cronograma próprio) que **caibam em 7 dias** (a carência do app, ADR-0045 §5);
   - quando todas falharem: **cancelar a assinatura**.

   Os nomes exatos das opções mudam entre versões do painel: confira na tela e me avise se algo não existir.
2. Settings → Billing → **Customer portal**: ative e **salve a configuração padrão**. Sem ela, a sessão de troca de
   cartão falha. Basta habilitar a atualização de forma de pagamento; troca de plano e cancelamento são telas nossas e
   podem ficar desligados no portal.
3. Settings → Payments → métodos de pagamento: deixe **só cartão**. O app já envia o filtro de cartão no checkout, mas
   isso evita surpresas.

## 5. Variáveis no `backend/.env` local

Edite o `backend/.env` (nunca o `.env.example`). Descomente e preencha:

```
BILLING_PROVIDER=stripe
APP_BASE_URL=http://localhost:3000
STRIPE_SECRET_KEY=rk_test_...          # passo 2
STRIPE_WEBHOOK_SECRET=whsec_...        # passo 6
STRIPE_PRICE_PLUS=price_...            # passo 3
STRIPE_PRICE_PRO=price_...             # passo 3
```

Para voltar ao simulado (sem rede), basta `BILLING_PROVIDER=simulated`.

## 6. Webhooks locais com a Stripe CLI

1. `stripe login` (escolha a conta em modo de teste).
2. Em um terminal separado, deixe rodando:

   ```
   stripe listen --forward-to localhost:8080/webhooks/billing/stripe
   ```

3. A CLI imprime `Ready! Your webhook signing secret is whsec_...`. Copie esse valor para `STRIPE_WEBHOOK_SECRET`
   (passo 5). Ele é **diferente** do segredo de um endpoint criado no Dashboard.
4. Suba a API a partir de `backend/` (perfil `local`, como de costume). No log de subida confira:
   - `Billing provider provider=stripe`;
   - `Stripe prices match the plan catalog` (os Prices conferem). Se aparecer
     `Stripe prices not validated: checkout and plan changes stay closed`, volte ao passo 3.
5. Cada evento encaminhado aparece na CLI com `200`. O app só grava o evento e responde; o processamento é do job de
   5 s. Para reenviar um evento (teste de repetição): `stripe events resend evt_...`.

## 7. Roteiro de testes

### Preparação

```
TOKEN=$(./infrastructure/scripts/local-token.sh)           # ana; o token vale 5 minutos
WS=$(curl -s -X POST -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/v1/users/me | sed -E 's/.*"workspaceId":"([^"]+)".*/\1/')
API=http://localhost:8080/api/v1/workspaces/$WS
```

Atalhos: `GET $API/subscription` mostra plano, estado e datas. `POST $API/billing/checkout` recebe
`{"plan":"PLUS"}` e devolve `{url, expiresAt}`. Abra a `url` no navegador. Depois do pagamento, a Stripe volta para
`{APP_BASE_URL}/profile/plan?checkout=cs_...` (a tela é da Parte D; a página pode dar 404 e não importa). Copie o
`cs_...` da barra de endereço e confirme: `POST $API/billing/checkout/cs_.../confirm`.

Cartões de teste publicados pela Stripe (qualquer validade futura, qualquer CVC; confira a página
[Testing](https://docs.stripe.com/testing) se algum número mudar):

| Cartão | Resultado |
|---|---|
| `4242 4242 4242 4242` | aprovado |
| `4000 0076 0000 0002` | aprovado, emitido no Brasil |
| `4000 0000 0000 9995` | recusado (fundos insuficientes) |
| `4000 0000 0000 0341` | *Decline after attaching*: anexa com sucesso e **falha na cobrança** (para a falha de renovação; confirmado na documentação da Stripe) |

### Cenários

| # | Cenário | Ação | O que conferir no app |
|---|---|---|---|
| 1 | Assinar o Plus | checkout `PLUS`, cartão `4242...`, confirmar | `confirm` → `200`, `plan=PLUS`, `status=ACTIVE`. Em `subscriptions`: `provider=STRIPE`, `origin=PROVIDER`, `price_amount=29.9000`. Auditoria `CHECKOUT_COMPLETED`. Webhooks `PROCESSED`. |
| 2 | Cartão do Brasil | repita o 1 com `4000 0076 0000 0002` (Workspace novo, ou depois de cancelar e expirar) | igual ao 1 |
| 3 | Cartão recusado | checkout, cartão `4000 0000 0000 9995` | a Stripe mostra o erro na página dela e **não conclui**; `confirm` → `202`; nenhuma assinatura nasce |
| 4 | Confirmação antes do webhook | repita o 1 e chame `confirm` na hora | `200`; o webhook que chega depois só confere (sem auditoria nova) |
| 5 | Fechou a aba antes de voltar | pague e **não** chame `confirm` | em até ~10 s o webhook cria a assinatura sozinho (`checkout.session.completed`) |
| 6 | Assinar durante o trial | `POST $API/subscription/trial`; depois checkout `PRO` | a linha do trial vira `EXPIRED` (`TRIAL_CONVERTED`) e nasce a `PROVIDER` em `TRIALING` até o fim do trial. Na Stripe, a assinatura está `trialing` com `trial_end` igual. |
| 7 | Primeira cobrança no fim do trial | passo "test clocks" abaixo | `TRIALING` → `ACTIVE` (webhook `invoice.paid`) |
| 8 | Upgrade Plus → Pro | `POST $API/subscription/plan` `{"plan":"PRO"}` | `plan=PRO` na hora; no Dashboard há uma fatura com a diferença (prorata). Auditoria `PLAN_CHANGED`. |
| 9 | Downgrade Pro → Plus | `POST $API/subscription/plan` `{"plan":"PLUS"}` | `plan=PRO`, `pendingPlan=PLUS`; no Dashboard, um *subscription schedule* com 2 fases. No fim do ciclo (test clock) o plano vira `PLUS`. |
| 10 | Repetir a troca | repita o 8 ou o 9 | `200`, sem auditoria nova |
| 11 | Cancelar e retomar | `POST $API/subscription/cancel`, depois `.../resume` | `CANCELED` com o direito até `currentPeriodEnd`; `resume` volta a `ACTIVE`. Na Stripe, `cancel_at_period_end` liga e desliga. |
| 12 | Trocar o cartão | `POST $API/billing/payment-method` | devolve `{url}` do portal; troque para outro cartão de teste e volte. Nenhum dado de cartão passa pelo app. |
| 13 | Evento repetido | `stripe events resend evt_...` | a CLI mostra `200`; a tabela não ganha linha nova (`event_id` único) |
| 11b | Cancelar, retomar e trocar de plano no trial | com a assinatura do provedor em `TRIALING` (cenário 6): `POST .../subscription/cancel`, `.../resume` e `.../plan` | cancelar: `status=CANCELED` com o direito até o fim do trial (na Stripe, `cancel_at_period_end` ligado e **nenhuma cobrança** no fim do trial); retomar: volta a `TRIALING`; trocar de plano (upgrade ou downgrade): vale **já**, sem fatura e sem prorata, e a primeira cobrança no fim do trial já é no preço novo. Durante `PAST_DUE` as três ações dão 409. |
| 14 | Falha de cobrança e carência | passo "test clocks" abaixo, com `4000 0000 0000 0341` | `PAST_DUE`, `graceEndsAt` ≈ primeira falha + 7 dias, auditoria `PAYMENT_FAILED` |
| 15 | Recuperação | no portal troque o cartão para `4242...` e avance o relógio até a nova tentativa | volta a `ACTIVE` (`PAYMENT_RECOVERED`) |
| 16 | Carência acabando | deixe todas as tentativas falharem | `EXPIRED` pelo job local (≤ 1 h depois do prazo, `GRACE_ENDED`) ou pelo webhook, o que vier primeiro |
| 17 | Reconciliação | pare o `stripe listen`, cancele a assinatura no Dashboard e espere a rodada horária (minuto 35; para acelerar, suba a API com `SHF_BILLING_RECONCILIATION_CRON="0 */2 * * * *"`) | a assinatura local vai a `EXPIRED` com a causa `RECONCILED`; métrica `shf_billing_reconciliation_divergences_total` +1 |
| 19 | Expiração consulta o provedor | com a assinatura do provedor em trial (cenário 6), avance o relógio para depois do fim do trial **e** faça o pagamento da primeira fatura na Stripe; rode o job de expiração (minuto 5 de cada hora) ou espere a hora | o job **consulta a Stripe antes de expirar**: com a Stripe dizendo `active`, a assinatura vira `ACTIVE` (causa `RECONCILED`), não `EXPIRED`. Se a Stripe disser `canceled`, expira. |
| 20 | Expiração com a Stripe fora | repita o 19 com a API sem alcançar a Stripe (rede cortada) | a linha vencida **não** expira até `shf.billing.expiry-grace-margin` (24 h) depois do prazo; passada a margem, expira como antes (`PERIOD_ENDED`) |
| 18 | Provedor fora | pare a rede ou use uma chave revogada | ações respondem `503 BILLING_UNAVAILABLE`; os entitlements vigentes continuam; nada local muda |

### Test clocks (renovação, fim do trial e falha)

Um *test clock* só vale para clientes criados **já ligados a ele**, e o app cria o cliente sozinho. Para usar o relógio,
crie o cliente você mesmo e o entregue ao app antes do checkout:

1. Crie o relógio e o cliente (CLI, em modo de teste):

   ```
   stripe test_helpers test_clocks create --frozen-time $(date +%s) --name shf-local
   stripe customers create --test-clock clock_... -d "metadata[workspaceId]=$WS" -d email=ana@example.com
   ```

2. Registre o cliente para o Workspace (assim o app o reutiliza no checkout). Pelo `psql` do container do Postgres:

   ```
   insert into billing_customers (workspace_id, provider, customer_id, created_at)
   values ('<WS>', 'STRIPE', 'cus_...', now());
   ```

   Se o Workspace já tem uma linha, use `update ... set customer_id = 'cus_...'`.
3. Faça o checkout normalmente (ele usa esse cliente).
4. Avance o relógio e deixe os webhooks chegarem:

   ```
   stripe test_helpers test_clocks advance clock_... --frozen-time <epoch futuro>
   ```

   - Fim do trial: avance até o dia seguinte ao `trial_end` (cenário 7).
   - Renovação: avance 1 mês (cenários 9 e 15).
   - Falha: cartão `4000 0000 0000 0341` no checkout e avance 1 mês (cenários 14 a 16).
5. Ao terminar, apague o relógio (`stripe test_helpers test_clocks delete clock_...`).

> **Para a Parte D (telas).** O upgrade usa `payment_behavior=pending_if_incomplete`: se a cobrança da diferença não passar, a
> Stripe **não** aplica o plano novo e a API responde `200` com o estado real, ainda no plano antigo. A tela precisa comparar
> o plano devolvido com o pedido e avisar que o upgrade não foi concluído (cartão a atualizar), em vez de mostrar sucesso.

## 8. Confirmar o mínimo do `trial_end`

O ADR-0047 §5.2 assume que a Stripe exige o `trial_end` a pelo menos **48 horas** no futuro e que, com menos que isso,
o app cobra na hora. O valor está em `shf.billing.min-trial-end` (padrão `48h`) e **precisa ser confirmado aqui**:

1. Inicie o trial (`POST $API/subscription/trial`).
2. Encurte o trial no banco para daqui a ~49 h e faça o checkout:

   ```
   update subscriptions set current_period_end = now() + interval '49 hours' where workspace_id = '<WS>' and origin = 'TRIAL';
   ```

   Esperado: a sessão abre e o cartão não é cobrado agora.
3. Repita com `47 hours`. Com o padrão de 48 h, o app já **não** manda o `trial_end` (cobrança imediata) e a sessão cobra
   agora. Para ver o que a Stripe faz de fato, suba a API com `SHF_BILLING_MINTRIALEND=1h` e repita: se a Stripe recusar,
   o log da API mostra `Stripe call failed operation=startCheckout status=400 code=...` e a ação responde `503`.
4. Anote o **menor** valor que a Stripe aceitou. Se não for 48 h, me diga o número: o ajuste é só a propriedade.

## 9. O que conferir no app em cada passo

Consultas úteis (só ids, estados e códigos; rode no `psql` do Postgres local):

```
select plan, status, origin, provider, price_amount, current_period_end, grace_ends_at, cancel_at_period_end, pending_plan
  from subscriptions where workspace_id = '<WS>' order by created_at;
select cause, from_status, to_status, plan, provider_event_id is not null as from_webhook, occurred_at
  from subscription_audit where workspace_id = '<WS>' order by occurred_at;
select event_type, status, attempts, last_error_code, received_at from billing_webhook_events order by received_at desc limit 20;
```

- **Webhooks**: `PENDING` some em segundos. `IGNORED` com `UNKNOWN_SUBSCRIPTION` ou `UNHANDLED_TYPE` é normal.
  `FAILED` **não** é normal: anote o `last_error_code` (`WORKSPACE_MISMATCH`, `SUBSCRIPTION_CONFLICT`,
  `PROVIDER_UNAVAILABLE`...). O evento também fica no painel da CLI.
- **Métricas** (`/actuator/prometheus`, porta de gerenciamento do ambiente): `shf_billing_webhook_events_total{state=...}`,
  `shf_billing_webhook_invalid_signature_total`, `shf_billing_webhook_livemode_rejected_total`,
  `shf_billing_reconciliation_divergences_total`, `shf_billing_reconciliation_runs_total{result=...}`,
  `shf_billing_provider_failures_total{operation=...}` e `shf_billing_prices_mismatch_total`.
- **Logs**: não devem ter corpo de webhook, chave, `whsec_` nem e-mail. Os ids da Stripe só aparecem em nível debug.
  Confira com `grep -E "rk_test|whsec_|sk_test" <log>`: o resultado tem de ser **vazio**.
- **Eventos**: `subscription.changed` e `entitlements.changed` na `outbox_events`, com as causas do ADR-0047 §9.

## 10. Encerrar

1. Pare o `stripe listen`. Apague os *test clocks* e, se quiser, os clientes e as assinaturas de teste.
2. Para voltar ao simulado: `BILLING_PROVIDER=simulated` (ou apague as variáveis `STRIPE_*` do `.env`).
3. Rotação ou vazamento: revogue a chave em Developers → API keys, crie outra e atualize só o `backend/.env`. Para o
   segredo do webhook, pare e rode de novo o `stripe listen` e atualize `STRIPE_WEBHOOK_SECRET`.
4. Me mande, **sem chaves**: o resultado de cada cenário (passou/falhou e o código observado), o mínimo do `trial_end` e
   qualquer permissão da chave restrita que tenha faltado. A produção fica para o M14.

## 11. Notas de operação

- **Cliente órfão.** O cliente da Stripe é criado com a chave de idempotência `shf:customer:<workspaceId>`. Se a gravação local
  falhar depois da criação, repetir o checkout recebe o mesmo cliente de volta, e não cria outro. A Stripe só guarda
  as chaves por um tempo limitado (cerca de 24 h, **a confirmar**: o SDK não documenta o prazo). Passado esse prazo, uma repetição cria
  outro cliente, e o antigo fica sem uso no painel (pode ser apagado à mão).
- **Webhook que mata o processo.** Cada reserva do evento conta como uma tentativa. Depois de 10 reservas sem conclusão o
  evento vira `FAILED` com `LEASE_EXPIRED`.
