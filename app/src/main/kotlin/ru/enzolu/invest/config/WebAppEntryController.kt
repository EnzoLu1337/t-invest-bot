package ru.enzolu.invest.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebAppEntryController {
    @GetMapping("/", "/web/")
    fun entry(): ResponseEntity<Void> = ResponseEntity.status(HttpStatus.FOUND)
        .header(HttpHeaders.LOCATION, "/web/index.html")
        .build()
}
