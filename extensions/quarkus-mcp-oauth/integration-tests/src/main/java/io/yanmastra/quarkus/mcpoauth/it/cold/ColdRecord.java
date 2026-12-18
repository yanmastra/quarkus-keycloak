package io.yanmastra.quarkus.mcpoauth.it.cold;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

@Entity
public class ColdRecord {
    @Id
    public String id;
}
