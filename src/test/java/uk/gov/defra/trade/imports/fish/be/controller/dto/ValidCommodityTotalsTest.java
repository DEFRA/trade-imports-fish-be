package uk.gov.defra.trade.imports.fish.be.controller.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ValidCommodityTotalsTest {
    @Test
    void leavesMissingCommoditiesToTheRequiredFieldConstraint() {
        assertThat(new ValidCommodityTotals.Validator().isValid(null, null)).isTrue();
    }
}
