-- Assinaturas (spec 05.4.1, ADR-0045, ADR-0046 §4): o titular é o Workspace. O Free é implícito (não há linha);
-- só PLUS e PRO são gravados. Não guarda dado de pagamento: IDs do provedor entram na migration da Parte C.
create table subscriptions (
  id                    uuid          primary key,
  workspace_id          uuid          not null,
  plan                  varchar(16)   not null,
  status                varchar(16)   not null,
  -- Como nasceu; imutável. É a origem TRIAL que o índice único limita a uma por Workspace.
  origin                varchar(16)   not null,
  catalog_version       varchar(32)   not null,
  -- Preço contratado (BRL); nulo no trial. Dinheiro: numeric(19,4), nunca float.
  price_amount          numeric(19,4),
  price_currency        char(3)       not null default 'BRL',
  current_period_start  timestamptz   not null,
  current_period_end    timestamptz   not null,
  -- Só em PAST_DUE: o fim da carência de 7 dias (ADR-0045 §5).
  grace_ends_at         timestamptz,
  cancel_at_period_end  boolean       not null default false,
  -- Downgrade Pro para Plus agendado para o fim do ciclo.
  pending_plan          varchar(16),
  -- Só em EXPIRED.
  ended_at              timestamptz,
  created_by            uuid          not null,
  created_at            timestamptz   not null,
  updated_at            timestamptz   not null,
  version               bigint        not null default 0,
-- Sem cascade: dado de cobrança nunca some junto com o Workspace por acidente (retenção de 5 anos, ADR-0045 §11).
  constraint fk_subscriptions_workspace foreign key (workspace_id) references workspaces (id),
  constraint fk_subscriptions_created_by foreign key (created_by) references users (id),
  constraint ck_subscriptions_plan check (plan in ('PLUS', 'PRO')),
  constraint ck_subscriptions_status check (status in ('TRIALING', 'ACTIVE', 'PAST_DUE', 'CANCELED', 'EXPIRED')),
  constraint ck_subscriptions_origin check (origin in ('TRIAL', 'PROVIDER', 'SUPPORT')),
  constraint ck_subscriptions_catalog_version_not_blank check (btrim(catalog_version) <> ''),
  constraint ck_subscriptions_price check (price_amount is null or price_amount >= 0),
  constraint ck_subscriptions_currency check (price_currency = 'BRL'),
  constraint ck_subscriptions_period check (current_period_end > current_period_start),
  constraint ck_subscriptions_grace check ((status = 'PAST_DUE') = (grace_ends_at is not null)),
  constraint ck_subscriptions_ended check ((status = 'EXPIRED') = (ended_at is not null)),
  constraint ck_subscriptions_pending_plan check (pending_plan is null or (plan = 'PRO' and pending_plan = 'PLUS'))
);

-- No máximo uma assinatura vigente por Workspace.
create unique index uq_subscriptions_workspace_current on subscriptions (workspace_id) where status <> 'EXPIRED';

-- Um trial por Workspace, para sempre: INSERT ... ON CONFLICT DO NOTHING decide a corrida (ADR-0002/0003).
create unique index uq_subscriptions_workspace_trial on subscriptions (workspace_id) where origin = 'TRIAL';

-- Job de expiração (varredura de sistema): só o que ainda tem prazo a vencer.
create index ix_subscriptions_period_end on subscriptions (current_period_end)
  where status in ('TRIALING', 'CANCELED');
create index ix_subscriptions_grace_ends on subscriptions (grace_ends_at) where status = 'PAST_DUE';

-- Auditoria separada dos logs técnicos (05.12), só de inserção. Só ids e códigos. Sem FK para subscriptions: a trilha
-- sobrevive a qualquer reorganização da tabela de estado. Retenção de 5 anos após o fim, aplicada no M13.
create table subscription_audit (
  id               uuid         primary key,
  subscription_id  uuid         not null,
  workspace_id     uuid         not null,
  from_status      varchar(16),
  to_status        varchar(16)  not null,
  plan             varchar(16)  not null,
  cause            varchar(16)  not null,
  -- Nulo quando quem agiu foi o job.
  actor_user_id    uuid,
  occurred_at      timestamptz  not null,
  constraint fk_subscription_audit_workspace foreign key (workspace_id) references workspaces (id),
  constraint fk_subscription_audit_actor foreign key (actor_user_id) references users (id),
  constraint ck_subscription_audit_from check (from_status is null
    or from_status in ('TRIALING', 'ACTIVE', 'PAST_DUE', 'CANCELED', 'EXPIRED')),
  constraint ck_subscription_audit_to check (to_status in ('TRIALING', 'ACTIVE', 'PAST_DUE', 'CANCELED', 'EXPIRED')),
  constraint ck_subscription_audit_plan check (plan in ('PLUS', 'PRO')),
  constraint ck_subscription_audit_cause check (cause in ('TRIAL_STARTED', 'PERIOD_ENDED', 'GRACE_ENDED', 'SUPPORT',
                                                          'PROVIDER'))
);

create index ix_subscription_audit_workspace on subscription_audit (workspace_id, occurred_at);

-- A trilha nunca é reescrita. Exclusão fica reservada ao fluxo de exclusão de conta (M13).
create function subscription_audit_reject_update() returns trigger
  language plpgsql as
$$
begin
  raise exception 'subscription_audit is append-only';
end;
$$;

create trigger tr_subscription_audit_append_only
  before update on subscription_audit
  for each row execute function subscription_audit_reject_update();
