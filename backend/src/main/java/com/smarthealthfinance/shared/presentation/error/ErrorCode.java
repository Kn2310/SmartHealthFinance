package com.smarthealthfinance.shared.presentation.error;

import org.springframework.http.HttpStatus;

/**
 * Códigos de erro estáveis expostos pela API (specs 05.6).
 * Clientes devem depender do código, nunca da mensagem.
 */
public enum ErrorCode {

	MALFORMED_REQUEST(HttpStatus.BAD_REQUEST, "A requisição não pôde ser interpretada."),
	VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "A requisição contém dados inválidos."),
	UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Autenticação necessária."),
	FORBIDDEN(HttpStatus.FORBIDDEN, "Acesso negado."),
	NOT_FOUND(HttpStatus.NOT_FOUND, "Recurso não encontrado."),
	METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "Método não permitido para este recurso."),
	/** 409 genérico: precisa vir antes de qualquer 409 específico por causa de {@link #fromStatus}. */
	CONFLICT(HttpStatus.CONFLICT, "O recurso foi alterado por outra requisição ou está em estado incompatível."),
	NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "Formato de resposta não suportado."),
	UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Tipo de conteúdo não suportado."),
	PAYLOAD_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "Requisição excede o tamanho permitido."),
	SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Serviço temporariamente indisponível."),
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Erro interno inesperado."),
	USER_NOT_PROVISIONED(HttpStatus.NOT_FOUND, "Usuário ainda não provisionado."),
	USER_DISABLED(HttpStatus.FORBIDDEN, "Usuário desativado."),
	IDENTITY_CLAIMS_INCOMPLETE(HttpStatus.UNPROCESSABLE_CONTENT, "O token não contém os dados de identidade necessários."),
	/** Inexistente ou sem membership: indistinguíveis de propósito (ADR-0003). */
	WORKSPACE_NOT_FOUND(HttpStatus.NOT_FOUND, "Workspace não encontrado."),
	/** Inexistente ou de outro Workspace: indistinguíveis de propósito (ADR-0004). */
	ACCOUNT_NOT_FOUND(HttpStatus.NOT_FOUND, "Conta não encontrada."),
	ACCOUNT_ARCHIVED(HttpStatus.CONFLICT, "Conta arquivada não pode ser alterada."),
	/** Inexistente ou de outro Workspace: indistinguíveis de propósito (ADR-0005). */
	TRANSACTION_NOT_FOUND(HttpStatus.NOT_FOUND, "Transação não encontrada."),
	TRANSACTION_STATUS_CONFLICT(HttpStatus.CONFLICT, "A transação não permite esta mudança de status."),
	/** Inexistente ou de outro Workspace: indistinguíveis de propósito (ADR-0009). */
	IMPORT_NOT_FOUND(HttpStatus.NOT_FOUND, "Importação não encontrada."),
	IMPORT_STATUS_CONFLICT(HttpStatus.CONFLICT, "A importação não permite esta ação no status atual."),
	/** O arquivo inteiro foi recusado; o motivo vai em {@code details[0].code} (ADR-0009 §7). */
	IMPORT_FILE_REJECTED(HttpStatus.UNPROCESSABLE_CONTENT, "O arquivo não pôde ser importado."),
	/** Inexistente ou de outro Workspace: indistinguíveis de propósito (ADR-0023). */
	INSIGHT_NOT_FOUND(HttpStatus.NOT_FOUND, "Insight não encontrado."),
	/** Inexistente, de outro Workspace ou da outra direção: indistinguíveis de propósito (ADR-0032 §2). */
	RECURRING_SERIES_NOT_FOUND(HttpStatus.NOT_FOUND, "Série recorrente não encontrada."),
	/** Só um insight ativo pode ser dispensado (ADR-0023 §3). */
	INSIGHT_NOT_ACTIVE(HttpStatus.CONFLICT, "O insight não está mais ativo."),
	/** Inexistente ou de outro Workspace: indistinguíveis de propósito (ADR-0026). */
	CARD_NOT_FOUND(HttpStatus.NOT_FOUND, "Cartão não encontrado."),
	CARD_ARCHIVED(HttpStatus.CONFLICT, "Cartão arquivado não pode ser alterado."),
	/** Fatura passada sem lançamentos ou mês sem fatura com esse vencimento (ADR-0026 §4). */
	INVOICE_NOT_FOUND(HttpStatus.NOT_FOUND, "Fatura não encontrada."),
	/** Inexistente ou de outro Workspace: indistinguíveis de propósito (ADR-0035). */
	GOAL_NOT_FOUND(HttpStatus.NOT_FOUND, "Objetivo não encontrado."),
	/** A ação não é permitida no status atual do objetivo (ADR-0034 §1). */
	GOAL_STATUS_CONFLICT(HttpStatus.CONFLICT, "O objetivo não permite esta ação no status atual."),
	/** No máximo uma reserva de emergência ativa ou pausada por Workspace (ADR-0034 §3). */
	GOAL_RESERVE_ALREADY_EXISTS(HttpStatus.CONFLICT, "Já existe um objetivo de reserva de emergência."),
	/** A conta já é destino de outro objetivo ativo ou pausado (ADR-0034 §2.1). */
	GOAL_DESTINATION_IN_USE(HttpStatus.CONFLICT, "A conta já é o destino de outro objetivo."),
	/** Finalidade de consentimento desconhecida (ADR-0038 §7). */
	CONSENT_PURPOSE_NOT_FOUND(HttpStatus.NOT_FOUND, "Finalidade de consentimento não encontrada."),
	/** Conceder exige a versão vigente do termo (ADR-0038 §3). */
	CONSENT_TERMS_OUTDATED(HttpStatus.CONFLICT, "A versão do termo não é a vigente."),
	/** Ex.: guardar o histórico exige o uso de dados pelo Copilot ativo (ADR-0038 §2). */
	CONSENT_PREREQUISITE_MISSING(HttpStatus.CONFLICT, "Conceda antes o consentimento do qual este depende."),
	/** Mesma Idempotency-Key com conteúdo diferente (spec 05.6). */
	IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_CONTENT,
			"A Idempotency-Key já foi usada em uma requisição com outro conteúdo."),
	/** 429 genérico: precisa vir antes de qualquer 429 específico por causa de {@link #fromStatus}. */
	TOO_MANY_REQUESTS(HttpStatus.TOO_MANY_REQUESTS, "Muitas requisições. Tente novamente em instantes."),
	/** Sem o consentimento COPILOT_DATA_USE ativo (ADR-0040 §4). */
	COPILOT_CONSENT_REQUIRED(HttpStatus.FORBIDDEN, "O uso dos seus dados pelo Copilot precisa estar autorizado."),
	/** Rate limit por pessoa; o header Retry-After diz quando tentar de novo (ADR-0040 §4). */
	COPILOT_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Você fez perguntas demais em pouco tempo."),
	/** Quota do Workspace esgotada; resetsAt diz quando volta (ADR-0040 §4). */
	COPILOT_QUOTA_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "O limite de perguntas ao Copilot foi atingido."),
	/** Provedor fora, circuito aberto, Copilot desligado ou Redis fora (ADR-0040 §4). */
	COPILOT_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "O Copilot está indisponível no momento."),
	/** Alvo do contexto de entrada inexistente ou de outro Workspace: indistinguíveis de propósito (ADR-0040 §3). */
	COPILOT_CONTEXT_NOT_FOUND(HttpStatus.NOT_FOUND, "O item da pergunta não foi encontrado."),
	/** Conversa inexistente, de outra pessoa, expirada ou sem COPILOT_HISTORY (ADR-0040 §4). */
	COPILOT_CONVERSATION_NOT_FOUND(HttpStatus.NOT_FOUND, "Conversa não encontrada."),
	/** Replay de uma chave ainda em processamento (ADR-0040 §5). */
	COPILOT_REQUEST_IN_PROGRESS(HttpStatus.CONFLICT, "A pergunta ainda está sendo respondida."),
	/** Replay de uma pergunta já respondida numa conversa sem histórico (ADR-0040 §5). */
	COPILOT_ALREADY_ANSWERED(HttpStatus.CONFLICT, "Esta pergunta já foi respondida. Pergunte de novo."),
	/** Feedback sobre uma pergunta que não é da pessoa no Workspace, ou inexistente (ADR-0040 §8). */
	COPILOT_REQUEST_NOT_FOUND(HttpStatus.NOT_FOUND, "Pergunta não encontrada."),
	/** O plano não inclui o recurso; details trazem entitlement e requiredPlan (ADR-0045 §10, ADR-0046 §8, §9). */
	ENTITLEMENT_REQUIRED(HttpStatus.FORBIDDEN, "O plano atual não inclui este recurso."),
	/** Trial já usado ou assinatura vigente (ADR-0046 §5). */
	TRIAL_NOT_AVAILABLE(HttpStatus.CONFLICT, "O período de teste não está disponível para este Workspace."),
	/** O provedor de cobrança não respondeu ou está fora de operação; nada mudou localmente (ADR-0047 §2, §9). */
	BILLING_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "O serviço de cobrança está indisponível no momento."),
	/** Já há uma assinatura paga vigente: trocar de plano, não assinar de novo (ADR-0047 §5.1). */
	SUBSCRIPTION_ACTIVE(HttpStatus.CONFLICT, "O Workspace já tem uma assinatura vigente."),
	/** A ação exige uma assinatura paga em estado compatível (ADR-0047 §5.4, §5.5). */
	SUBSCRIPTION_NOT_ACTIVE(HttpStatus.CONFLICT, "O Workspace não tem uma assinatura paga ativa para esta ação."),
	/** Sessão de checkout inexistente ou de outro Workspace: indistinguíveis de propósito (ADR-0047 §5.3). */
	CHECKOUT_NOT_FOUND(HttpStatus.NOT_FOUND, "Sessão de checkout não encontrada.");

	private final HttpStatus status;
	private final String defaultMessage;

	ErrorCode(HttpStatus status, String defaultMessage) {
		this.status = status;
		this.defaultMessage = defaultMessage;
	}

	public HttpStatus status() {
		return status;
	}

	public String defaultMessage() {
		return defaultMessage;
	}

	/** Código genérico para um status HTTP sem mapeamento específico. */
	public static ErrorCode fromStatus(int status) {
		for (ErrorCode code : values()) {
			if (code.status.value() == status) {
				return code;
			}
		}
		return status >= 500 ? INTERNAL_ERROR : MALFORMED_REQUEST;
	}

}
