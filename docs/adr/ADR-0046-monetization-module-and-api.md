# ADR-0046 — Módulo `monetization`: domínio, dados, API e aplicação dos entitlements (M12, Parte B)

## Status

Accepted (2026-11-26). Texto aprovado pelo usuário em 2026-11-26, incluindo a flag de
transição (§12), a expiração pela data com job horário (§2, §7), os dispensados sem corte (§9) e o catálogo em JSON com `GET /plans` autenticado (§3, §5).

## Context

O ADR-0045 fixou o modelo: assinatura do Workspace, catálogo `plans-v1`, Free com 3 insights + 1 alerta de risco, Plus
e Pro com limites provisórios, trial de 10 dias opt-in, carência de 7 dias, porta `EntitlementReader` sem cache. Esta
parte implementa o módulo sem provedor de pagamento (Parte C): a única forma de sair do Free é o trial (e a troca
manual de suporte, Parte E).

Pontos do código que mudam:

- `CopilotAdmission` e `QuotaUsage` leem `CopilotLimits`, montado de `shf.copilot.limits.*` (`CopilotConfiguration`);
  o record rejeita zero.
- `GetCopilotUsage` devolve `provisional: true` fixo.
- `InsightQueries` lê a lista paginada (`findPage`), as contagens dos chips (`activeCounts`), os destaques, os
  relacionados e o detalhe sobre todos os ativos (`visible`, até 500). O badge da navegação usa
  `highlights.importantCount`.

## Decision

### 1. Módulo e camadas

`com.smarthealthfinance.monetization` com `domain`, `application`, `infrastructure`, `presentation`, como os demais.

- **Domínio:**
  - `Plan` (`FREE`, `PLUS`, `PRO`), `SubscriptionStatus` (`TRIALING`, `ACTIVE`, `PAST_DUE`, `CANCELED`, `EXPIRED`),
    `SubscriptionOrigin` (`TRIAL`, `PROVIDER`, `SUPPORT`);
  - agregado `Subscription` com as transições do ADR-0045 §5 (transição inválida → exceção de domínio);
  - `PlanCatalog` (`plans-v1`) e `EntitlementResolver`, função pura: assinatura vigente + instante + catálogo →
    `Entitlements`.
- **Application:**
  - porta pública `EntitlementReader` e o record `Entitlements` (únicas peças visíveis para outros módulos);
  - casos de uso `GetPlans`, `GetSubscription`, `StartTrial`, `ExpireSubscriptions` (job).
- **Dependências:** só `identity` (`CurrentUserService`, `WorkspaceAccessGuard`) e `shared`. Nenhum módulo financeiro.

### 2. `Entitlements` (snapshot imutável)

```text
Entitlements(plan, status | null, catalogVersion, provisional,
             copilot: CopilotAllowance | null,      // null = sem COPILOT
             insights: InsightsAllowance(full, visibleLimit, riskAlertBonus),
             openFinance: false)
CopilotAllowance(dailyQuestions, monthlyQuestions, monthlyInputTokens, ratePerMinute)
```

- **Resolução pelas datas, na leitura:** `TRIALING` até `currentPeriodEnd`; `CANCELED` até `currentPeriodEnd`;
  `PAST_DUE` até `graceEndsAt`. Passou a data → Free, mesmo antes do job gravar `EXPIRED`. Nunca concede além do
  prazo por atraso do job.
- `provisional` = o catálogo marca seus números como não calibrados (`plans-v1`: verdadeiro).

### 3. Catálogo `plans-v1`

- Recurso `backend/src/main/resources/monetization/plans-v1.json`, carregado e validado no boot (como os prompts do
  Copilot): chaves conhecidas, inteiros ≥ 0, preço decimal com 2 casas em BRL lido como `BigDecimal`.
- Conteúdo: os números do ADR-0045 §2 e §7. Mudar número = `plans-v2` (nova versão do arquivo); a assinatura guarda
  a versão do catálogo em que foi criada, e os entitlements seguem a versão vigente da assinatura.
- **Adendo (2026-12-02, aprovado pelo usuário):** enquanto só existir `plans-v1`, só um catálogo é carregado. A
  escolha do catálogo pela versão gravada na assinatura entra junto com o `plans-v2`. Até lá, uma assinatura com
  versão diferente da carregada é tratada como falha de leitura dos entitlements: o Copilot responde 503 e os
  Insights seguem a regra do Free (§8, §9). O loader também rejeita catálogo incoerente no boot: `ratePerMinute`,
  `dailyQuestions`, `monthlyQuestions` ou `monthlyInputTokens` iguais a 0 em plano com `COPILOT`, e plano pago sem
  `COPILOT` ou sem `INSIGHTS_FULL`.

### 4. Dados (migration `V27__create_subscriptions.sql`, só aditiva, sem backfill)

`subscriptions`:

| Coluna | Tipo | Regra |
|---|---|---|
| `id` | `uuid` (v7) | PK |
| `workspace_id` | `uuid` | FK `workspaces`, `not null` |
| `plan` | `varchar(16)` | `check in ('PLUS','PRO')` (o Free não tem linha) |
| `status` | `varchar(16)` | `check` nos 5 estados |
| `origin` | `varchar(16)` | `check in ('TRIAL','PROVIDER','SUPPORT')` |
| `catalog_version` | `varchar(32)` | `not null` |
| `price_amount` | `numeric(19,4)` | `null` no trial; `>= 0` |
| `price_currency` | `char(3)` | `'BRL'` |
| `current_period_start`, `current_period_end` | `timestamptz` | `end > start` |
| `grace_ends_at` | `timestamptz` | só em `PAST_DUE` |
| `cancel_at_period_end` | `boolean` | `default false` |
| `pending_plan` | `varchar(16)` | downgrade agendado, `null` |
| `ended_at` | `timestamptz` | preenchido em `EXPIRED` |
| `created_by` | `uuid` | `userId` de quem iniciou |
| `created_at`, `updated_at`, `version` | | lock otimista |

- Índice único parcial `(workspace_id) where status <> 'EXPIRED'`: no máximo uma assinatura vigente.
- Índice único parcial `(workspace_id) where origin = 'TRIAL'`: um trial por Workspace, garantido pelo banco
  (`INSERT ... ON CONFLICT DO NOTHING`, padrão do ADR-0002/0003).
- IDs externos do provedor (`provider`, `provider_customer_id`, `provider_subscription_id`): migration da Parte C.

`subscription_audit` (só inserção, padrão `consent_audit`): `id`, `subscription_id`, `workspace_id`, `from_status`,
`to_status`, `plan`, `cause` (`TRIAL_STARTED`, `PERIOD_ENDED`, `GRACE_ENDED`, `SUPPORT`, `PROVIDER`), `actor_user_id`
(nulo no job), `occurred_at`. Retenção de 5 anos após o fim (ADR-0045 §11), aplicada no M13 com as demais.

**Adendo (2026-12-10, ADR-0047 §8, aprovado pelo usuário):** a V28, só aditiva, acrescenta:
- em `subscriptions`: `provider`, `provider_subscription_id` (único quando não nulo) e `provider_customer_id`;
- as tabelas `billing_customers` e `billing_webhook_events`;
- em `subscription_audit`: `provider_event_id`.

O check `ck_subscription_audit_cause` é recriado com as causas novas do §6.

### 5. API (todas sob autenticação; as do Workspace exigem membership e seguem a regra do 404)

| Método e caminho | Resposta |
|---|---|
| `GET /api/v1/plans` | `200 PlanCatalog` — versão, `provisional`, e por plano: código, preço (`Money` decimal string, BRL), limites e `trialDays` |
| `GET /api/v1/workspaces/{id}/subscription` | `200 SubscriptionView` |
| `POST /api/v1/workspaces/{id}/subscription/trial` | `201 SubscriptionView` (criou) · `200` (já em trial: idempotente) · `409 TRIAL_NOT_AVAILABLE` (trial já usado ou assinatura vigente) |

`SubscriptionView`:

```json
{
  "plan": "FREE | PLUS | PRO",
  "status": "TRIALING | ACTIVE | PAST_DUE | CANCELED | null",
  "currentPeriodEnd": "ISO-8601 | null",
  "graceEndsAt": "ISO-8601 | null",
  "cancelAtPeriodEnd": false,
  "pendingPlan": "PLUS | null",
  "trial": { "available": true, "days": 10 },
  "entitlements": {
    "copilot": { "dailyQuestions": 10, "monthlyQuestions": 100, "ratePerMinute": 3 } | null,
    "insights": { "full": true, "visibleLimit": null, "riskAlertBonus": null },
    "openFinance": false
  },
  "catalogVersion": "plans-v1",
  "provisional": true
}
```

- `monthlyInputTokens` não é exposto (detalhe de custo, não da pessoa).
- Uso do Copilot continua em `GET /copilot/usage` (ADR-0040 §8): `monetization` não depende de `copilot`. É a
  leitura do `/usage` da `05.6`.
- Todos os membros podem ler; iniciar o trial exige membership (no MVP só há `OWNER`, ADR-0003). Quando houver outros
  papéis, `requireOwner` (revisão do ADR-0003).
- Sem `Idempotency-Key` no trial: o índice único já torna a operação idempotente.
- Checkout, portal e cancelamento: Parte C.

### 6. Eventos (outbox, v1, payload só com ids e códigos)

- `subscription.changed`: `subscriptionId`, `plan`, `status`, `previousStatus`, `cause`, `catalogVersion`. Na mesma
  transação de cada transição.
- `entitlements.changed`: `plan`, `catalogVersion`, `effectiveAt`. Emitido quando o plano efetivo muda (início e fim do
  trial, expiração).
- Sem consumidor no MVP (ADR-0045 §9).
- **Adendo (2026-12-10, ADR-0047 §9, aprovado pelo usuário):** `cause` ganha valores novos, e o formato do payload
  continua o mesmo (mudança aditiva, v1):
  - `CHECKOUT_COMPLETED`, `TRIAL_CONVERTED`, `PLAN_CHANGED`, `DOWNGRADE_SCHEDULED`;
  - `CANCEL_REQUESTED`, `RESUMED`;
  - `PAYMENT_FAILED`, `PAYMENT_RECOVERED`, `RECONCILED`.

  O `entitlements.changed` também sai quando o plano efetivo muda por ação do provedor.

### 7. Job de expiração

- `ExpireSubscriptions`: a cada hora, no fuso de negócio, move para `EXPIRED` o que passou de `currentPeriodEnd`
  (`TRIALING`, `CANCELED`) ou de `graceEndsAt` (`PAST_DUE`), grava auditoria e eventos. Idempotente (lock otimista;
  linha já `EXPIRED` é ignorada). Por causa do §2, o atraso do job não concede nada a mais (aprovado).

### 8. Copilot (adendos ao ADR-0039 §10 e ao ADR-0040 §4/§8)

- `CopilotAdmission`: depois de "ligado", lê `EntitlementReader`.
  - `copilot == null` → novo `AdmissionCode.ENTITLEMENT_REQUIRED` → `403 ENTITLEMENT_REQUIRED`
    (`details`: `entitlement=COPILOT`, `requiredPlan=PLUS`).
  - Leitura falhou → `UNAVAILABLE` → `503 COPILOT_UNAVAILABLE`.
  - Rate limit: capacidade = `ratePerMinute`, recarga = 60 s ÷ `ratePerMinute` (Plus = 3 e 20 s, igual a hoje; Pro =
    6 e 10 s). Mesma chave Redis.
  - Quota: os três limites vêm da `CopilotAllowance`; o `QuotaUsage` recebe os limites por parâmetro.
- `shf.copilot.limits.daily-questions`, `monthly-questions`, `monthly-input-tokens`, `bucket-capacity` e
  `refill-interval` saem da configuração; ficam `enabled` e o fuso.
- `429 COPILOT_QUOTA_EXCEEDED` ganha `details` `window` (`DAY`/`MONTH`/`TOKENS`) e `plan`, sem mudar o que já existe.
- `GET /copilot/usage` ganha `plan`; `provisional` vem do catálogo; no Free, limites 0 e o uso já registrado.
- Histórico (`GET`/`DELETE` de conversas) não consulta entitlements: continua no Free (ADR-0045 §5).

### 9. Insights (adendos ao ADR-0021 §3, ADR-0023 e ADR-0024)

- Novo serviço `InsightVisibility` no `insights`: dados os ativos na ordem da lista e o `InsightsAllowance`, devolve o
  conjunto visível (3 primeiros + 1 alerta de risco, ADR-0045 §3). Plano completo → todos.
- Aplicação:
  - **lista** (`state=ACTIVE`): filtros e paginação sobre os visíveis; `total` = visíveis filtrados; ganha
    `visibility {limited, visible, hidden, requiredPlan}`;
  - **contagens dos chips** e `highlights.importantCount` (badge): só visíveis;
  - **destaques** e **relacionados**: só visíveis;
  - **detalhe** e ações (`seen`, `dismiss`, `feedback`) de um oculto → `403 ENTITLEMENT_REQUIRED`
    (`entitlement=INSIGHTS_FULL`); o `related` do detalhe só lista visíveis;
  - **dispensados** (`state=DISMISSED`): sem corte, porque no Free só um visível pode ser dispensado e no Plus todos
    eram visíveis (aprovado).
- Falha da leitura dos entitlements → regra do Free, sem erro.
- `ProcessDueInsights`, `RebuildInsights`, o Health e o contexto do Copilot não mudam.

### 10. Arquitetura (ArchUnit)

- `monetization` não depende de nenhum módulo além de `identity` e `shared`.
- Fora de `monetization`, só `application.port.EntitlementReader` e o pacote do record `Entitlements` são acessíveis
  (padrão do `ConsentReader`).
- Só `copilot` e `insights` dependem de `monetization`; os módulos financeiros (`accounts`, `transactions`, `cards`,
  `overview`, `analytics`, `health`, `forecast`, `goals`, `ingestion`, `consents`) não.
- Frontend: nenhuma regra de plano (Parte D, teste de conformidade).

### 11. Testes

- Tabela do `EntitlementResolver` (plano × estado × datas, inclusive as bordas) e do `InsightVisibility` (0–6 ativos,
  com e sem D14 vencida e D15, alerta dentro e fora dos 3, `DUE_SOON` que não conta).
- Domínio: transições válidas e inválidas da `Subscription`.
- ITs com Testcontainers: trial (201, 200 idempotente, 409, corrida de dois pedidos), job de expiração, eventos na
  outbox, auditoria.
- Copilot: Free → 403; Plus/Pro → limites e rate do plano; leitura de entitlements falhando → 503.
- Insights: Free com o corte em lista, chips, destaques, relacionados, detalhe e ações; Plus sem corte.
- **Módulo indisponível:** `EntitlementReader` que lança exceção → contas, transações, visão geral, cartões, Health,
  Forecast e Objetivos respondem igual; Insights no corte do Free; Copilot 503.
- Isolamento: os dois endpoints novos em `WorkspaceIsolationIT`.
- Contrato: snapshot do OpenAPI e `schema.d.ts` atualizados.

### 12. Transição até a UI (Parte D)

Ao entrar, a Parte B põe todo Workspace no Free. Sem as telas de paywall e de trial (Parte D), o Copilot do local, do
E2E e do staging passaria a mostrar um erro genérico.

- Flag `shf.monetization.enforcement` (padrão `false` nesta parte): desligada, o `EntitlementReader` trata o Workspace
  sem assinatura como se tivesse os entitlements do **Plus**, que são iguais às quotas provisórias de hoje (10/100/1M/3).
  O comportamento atual fica idêntico e o E2E não muda.
- Ligada, vale o ADR-0045 (Free implícito). Os testes da Parte B rodam com a flag ligada.
- A Parte D liga a flag por padrão junto com as telas e o E2E; a Parte E remove a flag ou a deixa só como chave de
  emergência (decisão da Parte E).

## Alternatives

- **Ligar o Free já na Parte B:** o Copilot quebra no local, no E2E e no staging até a Parte D.
- **Entitlements pela tabela sem olhar datas (só o job muda o estado):** o atraso do job concede dias a mais.
- **Uso do Copilot dentro de `/subscription`:** faria `monetization` depender de `copilot`.
- **Catálogo em tabela:** permite mudar preço sem deploy, mas tira o versionamento do código; o preço só é cobrado na
  Parte C.
- **`Idempotency-Key` no trial:** redundante com o índice único.
- **Cortar os dispensados no Free:** não protege nada que a pessoa já não tenha visto.

## Consequences

- Positivas: um ponto de decisão testável por tabela; Copilot e Insights mudam só na admissão e na leitura; nenhuma
  migration destrutiva.
- Negativas: duas leituras a mais por pedido do Copilot e uma por leitura de Insights (sem cache); a lista de Insights
  do Free deixa de paginar no banco (o corte é feito em memória sobre os ativos, já lidos até 500 hoje).

## Security / Privacy

- Nenhum dado de pagamento. `created_by` e `actor_user_id` são ids.
- Regra do 404 nos endpoints do Workspace; `ENTITLEMENT_REQUIRED` só depois da membership.
- Eventos, logs e métricas só com ids e códigos.

## Financial Integrity

- Nenhuma tabela, cálculo ou leitura financeira muda; o corte é só de exposição de Insights.
- Preço em `numeric(19,4)`/`BigDecimal`.

## Operational Impact

- Métricas: `shf.entitlement.denied{entitlement}`, `shf.subscriptions.expired`, `shf.entitlement.read.failed`.
- Job horário com log de contagem (sem ids).
- Runbook da troca manual de plano e painéis: Parte E.

## Related Specs

ADR-0045; ADR-0003; ADR-0021 §3; ADR-0023; ADR-0024; ADR-0039 §10; ADR-0040 §4/§5/§8; `05.4.1`, `05.6`, `05.7`.

## Date

2026-11-26
