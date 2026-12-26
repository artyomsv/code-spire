package dev.codespire.runworker;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** The number of one look at where finished builds are, for {@code RunWorkHeldElsewhere.placeOrder}. */
final class PlaceOrder {

    private static final String NEXT = "SELECT nextval('runworker.held_place_order')";

    private PlaceOrder() {
    }

    /** Ask for it before the row of the build is read. After the read it could belong to a newer look than the row does. */
    static long next(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(NEXT); ResultSet number = ps.executeQuery()) {
            number.next();
            return number.getLong(1);
        }
    }
}
