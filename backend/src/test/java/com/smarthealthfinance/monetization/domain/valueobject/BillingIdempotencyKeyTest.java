package com.smarthealthfinance.monetization.domain.valueobject;

import com.smarthealthfinance.shared.domain.InvalidValueException;
import org.junit.jupiter.api.Test;

import static com.smarthealthfinance.monetization.MonetizationFixtures.WORKSPACE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A chave que vai ao provedor leva o Workspace e a operação, e a do chamador é validada (ADR-0047 §5). */
class BillingIdempotencyKeyTest {

	@Test
	void noHeaderMeansNoKey() {
		assertThat(BillingIdempotencyKey.scoped(null, "checkout", WORKSPACE)).isNull();
	}

	@Test
	void theKeyIsScopedByOperationAndWorkspace() {
		String key = BillingIdempotencyKey.scoped("web:abc-123", "plan", WORKSPACE);

		assertThat(key).isEqualTo("shf:plan:" + WORKSPACE.value() + ":web:abc-123");
		assertThat(key).isNotEqualTo(BillingIdempotencyKey.scoped("web:abc-123", "cancel", WORKSPACE));
	}

	@Test
	void blankLongOrOddKeysAreRejected() {
		assertThatThrownBy(() -> BillingIdempotencyKey.scoped(" ", "plan", WORKSPACE))
				.isInstanceOf(InvalidValueException.class);
		assertThatThrownBy(() -> BillingIdempotencyKey.scoped("a".repeat(101), "plan", WORKSPACE))
				.isInstanceOf(InvalidValueException.class);
		assertThatThrownBy(() -> BillingIdempotencyKey.scoped("com espaço", "plan", WORKSPACE))
				.isInstanceOf(InvalidValueException.class);
		assertThat(BillingIdempotencyKey.scoped("a".repeat(100), "plan", WORKSPACE)).isNotNull();
	}

}
