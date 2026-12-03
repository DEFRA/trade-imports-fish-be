package uk.gov.defra.trade.imports.fish.be.controller.dto;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.math.BigDecimal;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = ValidCommodityTotals.Validator.class)
public @interface ValidCommodityTotals {
    String message() default "Commodity totals must match species weights";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<ValidCommodityTotals, CommodityFields> {
        @Override
        public boolean isValid(CommodityFields commodity, ConstraintValidatorContext context) {
            if (commodity == null || commodity.species() == null || commodity.species().isEmpty()
                || commodity.species().stream().anyMatch(species -> species == null
                    || species.netWeightKg() == null || !Double.isFinite(species.netWeightKg())
                    || (species.netFisheryProductWeightKg() != null
                        && !Double.isFinite(species.netFisheryProductWeightKg())))) {
                return true;
            }

            BigDecimal netWeight = BigDecimal.ZERO;
            BigDecimal fisheryWeight = BigDecimal.ZERO;
            for (SpeciesFields species : commodity.species()) {
                netWeight = netWeight.add(BigDecimal.valueOf(species.netWeightKg()));
                if (species.netFisheryProductWeightKg() != null) {
                    fisheryWeight = fisheryWeight.add(BigDecimal.valueOf(species.netFisheryProductWeightKg()));
                }
            }

            boolean valid = true;
            if (commodity.totalNetWeightKg() != null && Double.isFinite(commodity.totalNetWeightKg())
                && netWeight.compareTo(BigDecimal.valueOf(commodity.totalNetWeightKg())) != 0) {
                context.disableDefaultConstraintViolation();
                context.buildConstraintViolationWithTemplate("Total net weight must equal the sum of species weights")
                    .addPropertyNode("totalNetWeightKg").addConstraintViolation();
                valid = false;
            }
            if (commodity.totalNetFisheryProductWeightKg() != null
                && Double.isFinite(commodity.totalNetFisheryProductWeightKg())
                && fisheryWeight.compareTo(BigDecimal.valueOf(commodity.totalNetFisheryProductWeightKg())) != 0) {
                if (valid) {
                    context.disableDefaultConstraintViolation();
                }
                context.buildConstraintViolationWithTemplate(
                    "Total net fishery product weight must equal the sum of species weights")
                    .addPropertyNode("totalNetFisheryProductWeightKg").addConstraintViolation();
                valid = false;
            }
            return valid;
        }
    }
}
