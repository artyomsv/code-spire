package dev.codespire.orchestrator.readmodel;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.UnaryOperator;

/**
 * The newest model of each payer, so a review paid both ways names the model behind each of its two prices. The row's
 * own {@code model} is the newest of all, which is only one of them.
 *
 * @param api  the newest model no seat paid for, null when every call was a seat's
 * @param seat the newest model a subscription seat paid for, null when no seat paid
 */
public record PayerModels(ModelBadge api, ModelBadge seat) {

    /** A model and its vendor; {@code llmType} is empty when nobody has the model. */
    public record ModelBadge(String model, String llmType) {
    }

    /** The aggregates over {@code llm_charge c}, beside {@link SeatCost#COLUMNS}. */
    static final String COLUMNS = """
            (ARRAY_AGG(c.model ORDER BY c.priced_at DESC) FILTER (WHERE c.paid_by IS NULL))[1]     AS api_model,
            (ARRAY_AGG(c.model ORDER BY c.priced_at DESC) FILTER (WHERE c.paid_by IS NOT NULL))[1] AS seat_model
            """;

    /** The models alone; {@link #typedBy} adds the vendors once the result set is closed. */
    static PayerModels read(ResultSet rs) throws SQLException {
        return new PayerModels(untyped(rs.getString("api_model")), untyped(rs.getString("seat_model")));
    }

    PayerModels typedBy(UnaryOperator<String> vendorOf) {
        return new PayerModels(typed(api, vendorOf), typed(seat, vendorOf));
    }

    private static ModelBadge untyped(String model) {
        return model == null ? null : new ModelBadge(model, "");
    }

    private static ModelBadge typed(ModelBadge badge, UnaryOperator<String> vendorOf) {
        if (badge == null) {
            return null;
        }
        String vendor = vendorOf.apply(badge.model());
        return new ModelBadge(badge.model(), vendor == null ? "" : vendor);
    }
}
