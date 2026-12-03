package com.protopool.equipment;

import org.springframework.web.multipart.MultipartFile;

interface ListingImages {
    String store(MultipartFile file);
    byte[] read(String key);
    void discard(String key);
}
