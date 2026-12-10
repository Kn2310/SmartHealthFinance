# ADR-0047 — Provedor de billing: Stripe, só sandbox (M12, parte C)

## Status

Accepted (aprovado pelo usuário em 2026-12-10)

> Decisões do usuário (2026-12-10):
> - provedor **Stripe**, integrado pelo **SDK oficial**;
> - **só cartão** por enquanto;
> - **telas próprias** para trocar de plano e cancelar, com a troca de cartão na página hospedada;
> - no trial, a **cobrança começa no fim do trial**;
> - webhooks **gravados e processados depois**;
> - **confirmação no retorno** do checkout.

## Context

O ADR-0045 definiu o modelo: assinatura do Workspace, catálogo `plans-v1`, ciclo de vida e checkout hospedado. O
ADR-0046 entregou o módulo `monetization` sem provedor: só há trial e expiração. Esta parte conecta um provedor de
pagamento, **só em sandbox**, sem que o app jamais receba dados de cartão. Ela inclui:
- checkout hospedado;
- troca de plano e cancelamento;
- webhooks assinados e idempotentes;
- reconciliação;
- carência de 7 dias.

Comparativo feito em 2026-12-10, só com a documentação oficial (preços de tabela, antes de tributos):

| | Stripe | Asaas | Mercado Pago | Pagar.me |
|---|---|---|---|---|
| Checkout hospedado de assinatura | sim (`mode=subscription`) | sim, só cartão | link `init_point` | link de pagamento |
| Portal ou página hospedada para trocar o cartão | sim (`payment_method_update`) | não documentado | não documentado | não documentado |
| Prorrata no upgrade e downgrade no fim do ciclo | sim (`always_invoice`, *subscription schedule*) | não documentado | só no dia da cobrança | não documentado |
| Assinatura do webhook | HMAC-SHA256 com timestamp (`Stripe-Signature`) | token fixo no cabeçalho | `x-signature` | não documentado |
| Simulação do ciclo em sandbox | *test clocks* | confirmação manual | não verificado | não documentado |
| SDK Java oficial | `stripe-java` 34.x (JDK 8–25) | sim | não verificado | não encontrado |
| Cartão nacional | 3,99% + R$ 0,39, mais 0,7% do Billing | a partir de 1,99% + R$ 0,49 | página de taxas inacessível | não publicado |
| NFS-e | não | sim | não | não |

## Decision

### 1. Provedor e integração

1. **Stripe**, conta BR, em BRL. Na parte C só existe sandbox (*test mode*). Produção fica para o M14.
2. **SDK `com.stripe:stripe-java` 34.x** (dependência nova), usado **só** no adapter
   `monetization.infrastructure.billing.stripe`. O resto do módulo não conhece a Stripe (ArchUnit).
3. A versão da API da Stripe fica fixada pela do SDK. Atualizar o SDK é PR revisado, com o roteiro de sandbox
   repetido.
4. **Só cartão** (`payment_method_types = card`). Pix Automático e boleto ficam para depois, por adendo.

### 2. Porta `BillingProvider` (camada de aplicação)

| Operação | Uso |
|---|---|
| `startCheckout(workspace, plan, payerEmail, trialEnd?, returnUrls)` → `CheckoutStarted(sessionId, url, expiresAt)` | assinar |
| `checkoutResult(sessionId)` → `ProviderSubscription` ou "ainda não concluído" | confirmação no retorno |
| `changePlan(subscriptionRef, plan, when)` → `ProviderSubscription` | upgrade imediato ou downgrade no fim do ciclo |
| `cancelAtPeriodEnd(ref)` / `resume(ref)` → `ProviderSubscription` | cancelar e desfazer o cancelamento |
| `paymentMethodSession(customerRef, returnUrl)` → `url` | trocar o cartão |
| `fetch(ref)` → `ProviderSubscription` | webhooks e reconciliação |
| `verifyAndParse(rawBody, signatureHeader)` → `ProviderEvent(id, type, objectRef, livemode)` | webhook |

- `ProviderSubscription` é um snapshot neutro, sem nada da Stripe: ref, cliente, plano, estado do provedor, início e
  fim do período, `cancelAtPeriodEnd`, plano agendado, fim do trial e preço cobrado (`Money`).
- **Dois adapters:**
  - `StripeBillingProvider`, ativo com `shf.billing.provider=stripe`;
  - `SimulatedBillingProvider`, o padrão, usado no CI, nos testes, no E2E e no local sem chaves. Ele simula sessão,
    pagamento, falha e webhook com eventos assinados por um segredo de teste, do mesmo jeito que o Copilot simulado
    (ADR-0039).
- **Falha do provedor:** timeout, 5xx ou rede respondem `503 BILLING_UNAVAILABLE` nas ações. Nada muda localmente e
  os entitlements vigentes continuam (ADR-0045 §8).

### 3. Só sandbox

- **Na subida:** o adapter Stripe recusa uma chave que não seja de teste (`sk_test_` ou `rk_test_`). Com uma chave
  `live`, a API não sobe.
- **No webhook:** um evento com `livemode = true` é rejeitado (400) e contado numa métrica.
- **Chave restrita recomendada:** `rk_test_`, com escrita em Checkout Sessions, Customers, Subscriptions,
  Subscription Schedules e Billing Portal Sessions, e leitura em Prices, Invoices e Events.

### 4. Mapeamento

1. **Um cliente Stripe por Workspace.** É criado no primeiro checkout, com `metadata.workspaceId` e o e-mail do
   pagador vindo do IdP (ADR-0045 §11).
2. **Um Price por plano**, mensal e em BRL, configurado por ambiente: `STRIPE_PRICE_PLUS` e `STRIPE_PRICE_PRO`.
   - Na subida, o adapter lê os dois Prices e compara com o catálogo: valor (R$ 29,90 e R$ 79,90), moeda e intervalo
     mensal.
   - Se houver divergência, o checkout e a troca de plano falham fechados (`503 BILLING_UNAVAILABLE`), com log e
     métrica. O app nunca cobra um preço diferente do catálogo.
3. A assinatura e a sessão de checkout levam `metadata.workspaceId` e `metadata.plan`. A sessão também leva
   `client_reference_id = workspaceId`.
4. **Estados.** O estado da Stripe vira o do domínio (ADR-0045 §5). Quem valida e audita a transição é o domínio.

| Stripe | Domínio |
|---|---|
| `trialing` | `TRIALING` (origem `PROVIDER`) |
| `active` sem `cancel_at_period_end` | `ACTIVE` |
| `active` com `cancel_at_period_end` | `CANCELED` até `current_period_end` |
| `past_due` | `PAST_DUE`, com `grace_ends_at` = primeira falha + 7 dias |
| `canceled`, `unpaid` ou `incomplete_expired` | `EXPIRED` |
| `incomplete` | nenhuma assinatura ainda (o checkout não terminou) |
| `paused` | não usado (o `pause` não é oferecido) |

### 5. Fluxos

1. **Assinar (Free ou expirado):**
   - `POST /workspaces/{id}/billing/checkout {plan}` → `201 {url, expiresAt}`.
   - O frontend redireciona para a URL. CPF e endereço não são pedidos (cartão não exige).
   - Com uma assinatura paga vigente → `409 SUBSCRIPTION_ACTIVE`: nesse caso se usa a troca de plano.
2. **Assinar durante o trial:**
   - o checkout leva `subscription_data.trial_end` = fim do trial vigente, e a primeira cobrança cai nessa data;
   - quando o checkout é confirmado, a linha `TRIAL` termina (`EXPIRED`, causa `TRIAL_CONVERTED`) e nasce a linha
     `PROVIDER` em `TRIALING`, com o plano escolhido até o fim do trial;
   - na primeira fatura paga, ela vira `ACTIVE`;
   - se faltar menos que o mínimo da Stripe para `trial_end`, a cobrança é imediata. O mínimo é confirmado no
     roteiro de sandbox.
3. **Confirmar no retorno:**
   - `success_url` = `{APP_BASE_URL}{shf.billing.return-path}?checkout={CHECKOUT_SESSION_ID}`. O caminho da tela
     é definido na Parte D; a URL de volta é sempre montada no backend, nunca recebida do browser;
   - `POST /workspaces/{id}/billing/checkout/{sessionId}/confirm` busca a sessão na Stripe e aplica, idempotente com o
     webhook;
   - sessão de outro Workspace → `404 CHECKOUT_NOT_FOUND`;
   - sessão ainda não paga → `202`.
4. **Trocar de plano:** `POST /workspaces/{id}/subscription/plan {plan}`.
   - **Upgrade (Plus → Pro):** imediato, com `proration_behavior = always_invoice`. A Stripe cobra a diferença na
     hora. O plano muda quando a fatura é paga (webhook ou resposta da Stripe).
   - **Downgrade (Pro → Plus):** por *subscription schedule*, no fim do ciclo. Grava `pendingPlan` e responde `200`.
   - Repetir o mesmo plano não muda nada. Sem assinatura paga → `409 SUBSCRIPTION_NOT_ACTIVE`.
5. **Cancelar e desfazer:**
   - `POST .../subscription/cancel` aplica `cancel_at_period_end = true` (`CANCELED` até o fim do ciclo, sem
     reembolso; ADR-0045 §5);
   - `POST .../subscription/resume` volta a `ACTIVE` se o ciclo ainda não terminou;
   - os dois são idempotentes.
6. **Trocar o cartão:** `POST /workspaces/{id}/billing/payment-method` → `{url}` da sessão do portal com
   `flow_data.type = payment_method_update`. Nada de cartão passa pelo app.
7. **Falha de cobrança:**
   - a renovação falha → `PAST_DUE`, com `grace_ends_at` em 7 dias;
   - as novas tentativas da Stripe (configuradas pelo usuário no painel para caberem em 7 dias e cancelarem no fim)
     podem pagar → `ACTIVE`;
   - se a carência acabar sem pagamento, o job do ADR-0046 expira a assinatura **mesmo sem webhook**, e a
     reconciliação depois só confirma.
- Todas as rotas exigem membership (regra do 404) e entram na suíte de isolamento. Só o `OWNER` age (hoje é o único
  papel).
- Ações de escrita aceitam `Idempotency-Key`, repassada à Stripe como chave de idempotência dela.

### 6. Webhooks

1. **Rota:** `POST /webhooks/billing/stripe`, fora de `/api/v1`. Não usa autenticação de usuário nem CSRF; vale só a
   assinatura. O `SecurityConfig` libera **só** esse método e esse caminho (`permitAll`); qualquer outro caminho
   em `/webhooks/**` responde 401/404.
2. **Recebimento:**
   - o corpo cru é limitado a 64 KiB;
   - `Webhook.constructEvent` verifica a assinatura com o segredo `whsec_` e a tolerância padrão de 5 minutos.
     Durante uma rotação, as assinaturas novas também são aceitas;
   - assinatura inválida ou ausente → `400`, com uma métrica e um log sem o corpo.
3. **Gravação:** tabela `billing_webhook_events`.
   - Colunas: `provider`, `event_id` (único), tipo, ref do objeto, `livemode`, `received_at`, estado
     (`PENDING`/`PROCESSED`/`IGNORED`/`FAILED`), tentativas, `next_attempt_at` e código do último erro.
   - O payload **não** é guardado.
   - A gravação é `ON CONFLICT DO NOTHING`, e a resposta é sempre `200` rápido, inclusive para um evento repetido.
4. **Processamento:**
   - um job a cada 5 s pega os pendentes com `FOR UPDATE SKIP LOCKED`, busca o estado atual na Stripe (`fetch`) e
     aplica o snapshot;
   - por isso a ordem e a duplicidade dos eventos não importam;
   - uma falha transitória tenta de novo com backoff (até 10 vezes), e depois o evento vira `FAILED` com alerta
     (Parte E);
   - tipos fora da lista viram `IGNORED`.
5. **Tipos tratados:**
   - `checkout.session.completed`;
   - `customer.subscription.created`, `customer.subscription.updated` e `customer.subscription.deleted`;
   - `customer.subscription.trial_will_end`, que só é registrado;
   - `invoice.paid` e `invoice.payment_failed`.
6. **Auditoria:** cada transição aplicada vai para `subscription_audit`, com a causa e o `event_id` de origem.
7. **Retenção:** os eventos processados são apagados depois de 90 dias. A auditoria segue os 5 anos (ADR-0045 §11).

### 7. Reconciliação

- Job a cada hora: busca na Stripe toda assinatura `PROVIDER` não expirada e aplica o snapshot quando há
  divergência.
- Cada divergência é auditada com a causa `RECONCILED` e entra numa métrica.
- Uma falha da Stripe pula a rodada: nada muda e uma métrica registra.
- A reconciliação nunca cria assinatura. Uma sessão paga sem webhook é resolvida pela confirmação no retorno ou pelo
  reprocessamento do evento.

### 8. Dados (migration `V28`, só aditiva)

- `subscriptions` ganha:
  - `provider` (`STRIPE`, nulo no trial e no suporte);
  - `provider_subscription_id`, único quando não nulo;
  - `provider_customer_id`.
- Tabela nova `billing_customers`: `workspace_id` único, `provider` e `customer_id`.
- Tabela nova `billing_webhook_events` (§6).
- `subscription_audit` ganha a coluna `provider_event_id`, que pode ser nula. O check `ck_subscription_audit_cause`
  da V27 é recriado com as causas novas (§9). Só amplia, sem perda de dado.
- Nenhum dado de cartão, CPF ou endereço é gravado. O preço contratado continua `numeric(19,4)`, vindo do Price
  validado.

### 9. Eventos e contrato

- `subscription.changed` v1 ganha novos valores de `cause`, sem mudar o formato do payload (mudança aditiva):
  `CHECKOUT_COMPLETED`, `TRIAL_CONVERTED`, `PLAN_CHANGED`, `DOWNGRADE_SCHEDULED`, `CANCEL_REQUESTED`, `RESUMED`,
  `PAYMENT_FAILED`, `PAYMENT_RECOVERED` e `RECONCILED`. O `entitlements.changed` sai quando o plano efetivo muda.
- Erros novos: `503 BILLING_UNAVAILABLE`, `409 SUBSCRIPTION_ACTIVE`, `409 SUBSCRIPTION_NOT_ACTIVE` e
  `404 CHECKOUT_NOT_FOUND`.
- Rotas novas no snapshot do OpenAPI e no `schema.d.ts`. A rota do webhook fica fora do contrato público.

### 10. Exposição (adendo ao ADR-0044)

- No staging, o Caddy passa a publicar **só** `POST /webhooks/billing/stripe` para a API, com limite de corpo. O
  resto da API continua privado.
- O adendo ao ADR-0044 é registrado nesta parte. A mudança do Caddyfile e as variáveis do staging entram na Parte E.

### 11. Adendos datados nos ADRs aceitos

- **ADR-0045 §5 e §6:** o trial continua opt-in e sem cartão. Se o Workspace assinar durante o trial, o trial
  termina como `TRIAL_CONVERTED` e a assinatura paga começa em `TRIALING` até a data original, com a primeira cobrança
  nesse dia (§5.2). `TRIALING → ACTIVE` vem do provedor.
- **ADR-0046 §4 e §6:** as colunas e tabelas da V28 e as causas novas de `subscription.changed` e da auditoria.
- **ADR-0044:** a exposição pública só de `POST /webhooks/billing/stripe` (§10).

## Alternatives

- **Asaas:** taxa menor e NFS-e, mas o webhook só tem um token fixo, sem HMAC, e não há prorrata nem página
  hospedada para trocar o cartão. A troca de cartão teria de ser nossa e passaria perto de dado de pagamento.
- **Mercado Pago:** sem portal, prorrata só no dia da cobrança, configuração de webhook confusa para assinaturas e
  taxas não confirmadas.
- **Pagar.me:** documentação sem taxas, sem cartões de teste e sem assinatura de webhook, e no meio da migração para
  a Stone.
- **Cliente HTTP próprio:** nenhuma dependência nova, mas a verificação HMAC e os tipos ficariam por nossa conta.
- **Portal completo da Stripe:** menos código, mas a troca de plano e o cancelamento sairiam do app (preferência do
  produto: telas próprias).
- **Cobrar na hora durante o trial:** um caminho só, mas a pessoa perderia os dias que sobravam do trial.
- **Processar o webhook na requisição:** dependeria da ordem de chegada, que a Stripe não garante, e deixaria a
  resposta lenta.

## Consequences

- Positivas:
  - nenhum dado de pagamento no app;
  - o estado é sempre o da Stripe, aplicado pelo domínio;
  - eventos fora de ordem ou repetidos não causam efeito;
  - o CI não depende da Stripe (adapter simulado).
- Negativas:
  - dependência nova, `stripe-java`;
  - um job a mais a cada 5 s e outro a cada hora;
  - a taxa da Stripe é maior que a do Asaas. A estimativa do ADR-0045 §7 (~5% de taxa) fica em ~6% no Plus e ~5,2%
    no Pro, então a margem muda pouco;
  - sem NFS-e: a nota é decidida antes da cobrança real (M14).
- Um `TRIALING` com origem `PROVIDER` perde o acesso no fim do período se o webhook de pagamento atrasar. A
  confirmação, o job de 5 s e a reconciliação limitam essa janela. Risco aceito no sandbox.

## Security / Privacy

- **Webhook:** só com assinatura HMAC válida, com tolerância de 5 min contra replay. Nenhum corpo vai para log. O
  `event_id` é a chave de idempotência.
- **Segredos:** `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`, `STRIPE_PRICE_PLUS` e `STRIPE_PRICE_PRO` vêm só do
  ambiente; o repositório tem só `*.example` com placeholders. O usuário cria a conta e as chaves e configura os
  segredos (roteiro).
- **Dados enviados à Stripe:** e-mail do pagador e ids do Workspace e do plano em `metadata`. Nada financeiro do app
  vai para a Stripe.
- Ids da Stripe só nos logs de nível debug; métricas sem id.

## Financial Integrity

- O preço vem do catálogo, e o Price da Stripe é validado contra ele. A prorrata e a cobrança são calculadas pela
  Stripe. O app só registra o preço contratado (`numeric(19,4)`).
- A monetização não toca em saldos, transações, faturas, Health, Forecast nem Insights (ADR-0045).

## Operational Impact

- **Testes:**
  - unitários do mapeamento de estados;
  - ITs com o adapter simulado (checkout, confirmação, upgrade, downgrade, cancelamento, retomada, falha e carência,
    webhook inválido, repetido e fora de ordem, reconciliação);
  - teste do adapter Stripe com o servidor HTTP do teste fingindo ser a API da Stripe, sem rede;
  - ArchUnit isolando o SDK no adapter;
  - suíte de isolamento.
- **Roteiro manual de sandbox** (`docs/runbooks/billing-sandbox.md`), executado pelo usuário: criar a conta e os
  Prices de teste, configurar as novas tentativas, usar a Stripe CLI para encaminhar os webhooks e testar com os
  cartões de teste publicados e os *test clocks*.
- Métricas e alertas (Parte E): eventos por estado, assinatura inválida, `FAILED`, divergências da reconciliação e
  falhas da Stripe.

## Related Specs

ADR-0044, ADR-0045, ADR-0046; `05.4.1`, `05.6` (Billing), `05.7`, `05.12`. Documentação oficial da Stripe (Checkout
Subscriptions, Billing Portal deep links, Prorations, Subscription Schedules, Webhooks, Testing).

## Adendo (2026-12-10, revisão da Parte C, aprovado pelo usuário)

Decisões tomadas depois da revisão da implementação; o texto acima não foi reescrito.

1. **Expiração de linhas do provedor (§5.7, §7).** Antes de expirar uma linha com `provider_subscription_id`
   vencida (fim do trial do provedor, fim do ciclo cancelado ou da carência), o job consulta a Stripe (`fetch`) e
   aplica o snapshot pelo mesmo ponto único (`SubscriptionSync`, causa `RECONCILED` quando algo muda). Só expira se o
   prazo continuar vencido. Com a Stripe indisponível, espera `shf.billing.expiry-grace-margin` (padrão 24 h) além do
   prazo e então expira. `EXPIRED` continua terminal. Carência local vencida com a Stripe ainda em `past_due` expira.
2. **Metadata (§4).** A Stripe recebe só `workspaceId` e `plan` (mais o e-mail do customer, como no §4). Quando o
   webhook cria a linha, `created_by` é o OWNER do Workspace; na confirmação pelo retorno, quem confirmou.
3. **Saltos do provedor (§4).** `TRIALING → PAST_DUE` e `PAST_DUE → CANCELED` são aplicados em dois passos via
   `ACTIVE`, cada um com auditoria e evento e o mesmo `provider_event_id` (adendo no ADR-0045 §5).
4. **Trial do provedor (§4, §5.4, §5.5).** Cancelar, retomar e trocar de plano valem em `ACTIVE` e em `TRIALING`
   (origem `PROVIDER`); `PAST_DUE` continua `409 SUBSCRIPTION_NOT_ACTIVE`. Mapeamento: `trialing` +
   `cancel_at_period_end` → `CANCELED` até o fim do trial; retomar volta a `TRIALING`. A troca de plano no trial é
   imediata, nos dois sentidos, com `proration_behavior=none` (sem fatura até o fim do trial).
5. **Ajustes de implementação registrados:**
   - só cartão via `allowed_payment_method_types=[card]`, porque a API `2026-09-30.endive` em diante recusa
     `payment_method_types` no Checkout (§1);
   - `shf.billing.min-trial-end` padrão 48 h (a confirmar no roteiro de sandbox, §5.2);
   - V28: `provider` aceita também `SIMULATED` (adapter de testes) e `subscription_audit.cause` passa a `varchar(32)`
     (§8);
   - webhooks: o job reserva o lote em transação curta (`SKIP LOCKED` + lease em `next_attempt_at`) e chama a
     Stripe fora da transação; `BillingSyncException` nas rotas do usuário → `409 CONFLICT`;
   - `shf.billing.simulated.auto-pay=true` só é aceito nos perfis `local`, `dev` e `test`;
   - upgrade com pagamento pendente (`pending_if_incomplete`): a rota responde 200 com o plano real (o antigo) e a
     Parte D compara o plano devolvido com o pedido;
   - `CANCELED → PAST_DUE` também em dois passos via `ACTIVE`; transição ou snapshot que o domínio recusa vira
     `FAILED` sem retentativa;
   - snapshot com fim de ciclo anterior ao já aplicado é ignorado (exceto o fim da assinatura no provedor);
   - o lease do job de webhooks conta como tentativa (evento que nunca conclui chega a `FAILED`) e a gravação só
     altera evento ainda `PENDING`;
   - customer criado com chave de idempotência por Workspace (`shf:customer:<workspaceId>`);
   - o job de expiração trata cada linha isoladamente; falha conta em `shf.subscriptions.expiry.failures`;
   - o OWNER do Workspace é obtido pelo `WorkspaceAccessGuard.ownerOf` (só leitura, sem checar membership).

## Date

2026-12-10
