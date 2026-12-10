-- Provedor de billing (ADR-0047 §8, adendo ao ADR-0046 §4): só aditiva. Nenhum dado de cartão, CPF ou endereço:
-- só ids opacos do provedor e o estado dos webhooks. O payload do webhook nunca é gravado.

-- Referências do provedor na assinatura. SIMULATED é o adapter de CI, testes e local sem chaves (ADR-0047 §2).
alter table subscriptions
  add column provider                  varchar(16),
  add column provider_subscription_id  varchar(128),
  add column provider_customer_id      varchar(128),
  add constraint ck_subscriptions_provider check (provider is null or provider in ('STRIPE', 'SIMULATED')),
  -- Só a origem PROVIDER carrega o provedor (nulo no trial e no suporte) e sempre com a referência da assinatura.
  add constraint ck_subscriptions_provider_origin check ((origin = 'PROVIDER') = (provider is not null)),
  add constraint ck_subscriptions_provider_ref check ((provider is null) = (provider_subscription_id is null));

-- Uma assinatura do provedor corresponde a no máximo uma linha.
create unique index uq_subscriptions_provider_subscription on subscriptions (provider_subscription_id)
  where provider_subscription_id is not null;

-- Reconciliação horária: só as do provedor ainda não expiradas.
create index ix_subscriptions_provider_active on subscriptions (id)
  where provider_subscription_id is not null and status <> 'EXPIRED';

-- Um cliente do provedor por Workspace, criado no primeiro checkout (ADR-0047 §4.1). Sem cascade (retenção, ADR-0045).
create table billing_customers (
  workspace_id  uuid         primary key,
  provider      varchar(16)  not null,
  customer_id   varchar(128) not null,
  created_at    timestamptz  not null,
  constraint fk_billing_customers_workspace foreign key (workspace_id) references workspaces (id),
  constraint ck_billing_customers_provider check (provider in ('STRIPE', 'SIMULATED')),
  constraint ck_billing_customers_customer_not_blank check (btrim(customer_id) <> '')
);

create unique index uq_billing_customers_customer on billing_customers (provider, customer_id);

-- Webhooks gravados para processar depois (ADR-0047 §6.3). Sem payload: o estado atual vem de um fetch no provedor.
create table billing_webhook_events (
  id               uuid          primary key,
  provider         varchar(16)   not null,
  -- Chave de idempotência: o mesmo evento entregue duas vezes grava uma só linha (ON CONFLICT DO NOTHING).
  event_id         varchar(128)  not null,
  event_type       varchar(96)   not null,
  -- Assinatura (ou sessão de checkout) a que o evento se refere; nulo se o tipo não traz objeto conhecido.
  object_ref       varchar(128),
  livemode         boolean       not null,
  received_at      timestamptz   not null,
  status           varchar(16)   not null,
  attempts         integer       not null default 0,
  next_attempt_at  timestamptz   not null,
  -- Só um código (ex.: PROVIDER_UNAVAILABLE); nunca mensagem do provedor.
  last_error_code  varchar(48),
  processed_at     timestamptz,
  constraint ck_billing_webhook_events_provider check (provider in ('STRIPE', 'SIMULATED')),
  constraint ck_billing_webhook_events_status check (status in ('PENDING', 'PROCESSED', 'IGNORED', 'FAILED')),
  constraint ck_billing_webhook_events_attempts check (attempts >= 0),
  constraint ck_billing_webhook_events_event_not_blank check (btrim(event_id) <> '')
);

create unique index uq_billing_webhook_events_event on billing_webhook_events (provider, event_id);

-- Job de 5 s: só os pendentes, na ordem em que ficam devidos.
create index ix_billing_webhook_events_pending on billing_webhook_events (next_attempt_at)
  where status = 'PENDING';

-- Retenção de 90 dias dos processados e ignorados (ADR-0047 §6.7); FAILED fica para investigação.
create index ix_billing_webhook_events_retention on billing_webhook_events (processed_at)
  where status in ('PROCESSED', 'IGNORED');

-- Auditoria: o evento do provedor que originou a transição (nulo nas ações do usuário e dos jobs locais).
alter table subscription_audit
  add column provider_event_id varchar(128);

-- As causas novas do ADR-0047 §9 não cabem em varchar(16) (ex.: DOWNGRADE_SCHEDULED). Só amplia.
alter table subscription_audit
  alter column cause type varchar(32);

alter table subscription_audit
  drop constraint ck_subscription_audit_cause;

alter table subscription_audit
  add constraint ck_subscription_audit_cause check (cause in ('TRIAL_STARTED', 'PERIOD_ENDED', 'GRACE_ENDED',
    'SUPPORT', 'PROVIDER', 'CHECKOUT_COMPLETED', 'TRIAL_CONVERTED', 'PLAN_CHANGED', 'DOWNGRADE_SCHEDULED',
    'CANCEL_REQUESTED', 'RESUMED', 'PAYMENT_FAILED', 'PAYMENT_RECOVERED', 'RECONCILED'));
