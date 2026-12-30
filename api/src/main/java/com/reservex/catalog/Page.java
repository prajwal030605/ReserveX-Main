package com.reservex.catalog;

import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;

// Only the last ID travels in the cursor. Each query still filters by the current owner.
record Page<T extends Page.Item>(List<T> items, String nextCursor) {
    interface Item {
        UUID id();
    }

    static UUID after(String cursor, int limit) {
        if (limit < 1 || limit > 100) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_LIMIT", "Choose a limit between 1 and 100.");
        }
        if (cursor == null) return null;
        if (cursor.matches("[A-Za-z0-9_-]{22}")) {
            var bytes = ByteBuffer.wrap(Base64.getUrlDecoder().decode(cursor));
            return new UUID(bytes.getLong(), bytes.getLong());
        }
        throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "Reload the first page.");
    }

    static <T extends Item> Page<T> of(List<T> rows, int limit) {
        if (rows.size() <= limit) return new Page<>(rows, null);
        var id = rows.get(limit - 1).id();
        var bytes = ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        return new Page<>(rows.subList(0, limit), Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.array()));
    }
}
