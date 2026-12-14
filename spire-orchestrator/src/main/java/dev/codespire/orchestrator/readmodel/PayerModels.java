package dev.codespire.orchestrator.readmodel;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The newest model of each payer, so a review paid both ways names the model behind each of its two prices. The row's
 * own {@code model} is the newest of all, which is only one of them.
 *
 * @param api  the newest model no seat paid for, null when every call was a seat's
 * @param seat the newest model a subscription seat paid for, null when no seat paid
 */
public record PayerModels(ModelBadge api, ModelBadge seat) {

    /**
     * @param model   the name the charge recorded
     * @param modelId the model that name stands for, so an alias and its model are seen to be one; the recorded name
     *                when nobody has the model
     * @param llmType the vendor, empty when nobody has the model
     */
    public record ModelBadge(String model, String modelId, String llmType) {
    }

    /** The recorded names alone; {@link #namedBy} resolves them once the result set is closed. */
    static PayerModels read(ResultSet rs) throws SQLException {
        return new PayerModels(recorded(rs.getString("api_model")), recorded(rs.getString("seat_model")));
    }

    PayerModels namedBy(VendorBadges badges) {
        return new PayerModels(resolved(api, badges), resolved(seat, badges));
    }

    private static ModelBadge recorded(String model) {
        return model == null ? null : new ModelBadge(model, model, "");
    }

    private static ModelBadge resolved(ModelBadge badge, VendorBadges badges) {
        if (badge == null) {
            return null;
        }
        String vendor = badges.typeOf(badge.model());
        return new ModelBadge(badge.model(), badges.modelIdOf(badge.model()), vendor == null ? "" : vendor);
    }
}
