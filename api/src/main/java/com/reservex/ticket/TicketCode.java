package com.reservex.ticket;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.ImageIO;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.QRCodeWriter;

final class TicketCode {
    private TicketCode() {}

    // Keep the credential and image in memory. A QR service or a disk cache would receive a usable ticket.
    static String png(String credential) {
        try {
            var matrix = new QRCodeWriter().encode(credential, BarcodeFormat.QR_CODE, 296, 296);
            var image = new BufferedImage(matrix.getWidth(), matrix.getHeight(), BufferedImage.TYPE_BYTE_BINARY);
            for (int y = 0; y < matrix.getHeight(); y++) {
                for (int x = 0; x < matrix.getWidth(); x++) {
                    image.setRGB(x, y, matrix.get(x, y) ? 0 : 0xffffff);
                }
            }
            var bytes = new ByteArrayOutputStream();
            try (var out = new javax.imageio.stream.MemoryCacheImageOutputStream(bytes)) {
                if (!ImageIO.write(image, "png", out)) throw new IOException("PNG unavailable");
            }
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (WriterException | IOException failure) {
            throw new IllegalStateException("Ticket rendering unavailable.", failure);
        }
    }
}
