package com.protopool.equipment;

import com.protopool.common.exception.BadRequestException;
import com.protopool.common.exception.ResourceNotFoundException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.*;

@Component
class LocalListingImages implements ListingImages {
    private final Path directory;
    LocalListingImages(@Value("${protopool.upload-directory:${user.home}/.protopool/equipment-images}") String directory) {
        this.directory=Path.of(directory).toAbsolutePath().normalize();
    }

    public String store(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > 4L * 1024 * 1024) throw invalid();
        BufferedImage decoded;
        try (var input = new MemoryCacheImageInputStream(file.getInputStream())) {
            var readers=ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid();
            var reader=readers.next();
            try {
                if (!Set.of("jpeg","png").contains(reader.getFormatName().toLowerCase(Locale.ROOT))) throw invalid();
                reader.setInput(input,true,true);
                int width=reader.getWidth(0), height=reader.getHeight(0);
                if (width<1 || height<1 || width>6000 || height>6000 || (long)width*height>12_000_000) throw invalid();
                decoded=reader.read(0);
            } finally { reader.dispose(); }
        } catch (IOException | IllegalArgumentException ex) { throw invalid(); }
        double scale=Math.min(1,1600d/Math.max(decoded.getWidth(),decoded.getHeight()));
        var clean=new BufferedImage(Math.max(1,(int)(decoded.getWidth()*scale)),Math.max(1,(int)(decoded.getHeight()*scale)),BufferedImage.TYPE_INT_RGB);
        var g=clean.createGraphics();
        try { g.drawImage(decoded,0,0,clean.getWidth(),clean.getHeight(),Color.WHITE,null); }
        finally { g.dispose(); }
        String key=UUID.randomUUID()+".jpg";
        try {
            Files.createDirectories(directory);
            try (var out=Files.newOutputStream(directory.resolve(key),StandardOpenOption.CREATE_NEW)) {
                if (!ImageIO.write(clean,"jpeg",out)) throw new IOException("Image encoding failed");
            }
        } catch (IOException ex) { discard(key); throw new UncheckedIOException(ex); }
        return key;
    }

    private static BadRequestException invalid() { return new BadRequestException("Choose a valid JPEG or PNG up to 4 MiB and 12 megapixels."); }
    private static boolean stored(String key) { return key!=null && key.matches("[0-9a-f-]{36}\\.jpg"); }
    public byte[] read(String key) {
        if (!stored(key)) throw new ResourceNotFoundException("Listing image unavailable.");
        try { return Files.readAllBytes(directory.resolve(key)); }
        catch (NoSuchFileException ex) { throw new ResourceNotFoundException("Listing image unavailable."); }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
    }
    public void discard(String key) {
        if (!stored(key)) return;
        try { Files.deleteIfExists(directory.resolve(key)); }
        catch (IOException ex) { org.slf4j.LoggerFactory.getLogger(getClass()).warn("Could not remove unused listing image"); }
    }
}
