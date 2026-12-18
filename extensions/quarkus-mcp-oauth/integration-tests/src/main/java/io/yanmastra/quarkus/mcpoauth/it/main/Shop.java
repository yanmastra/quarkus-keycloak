package io.yanmastra.quarkus.mcpoauth.it.main;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

@Entity
public class Shop {
    @Id
    public String id;
}
