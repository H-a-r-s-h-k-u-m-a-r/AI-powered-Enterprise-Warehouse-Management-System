package com.warehouseos.iam;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;

@RestController
@Profile("local")
@RequestMapping("/api/v1/iam")
class IdentityController {

    private final IdentityDirectory directory;

    IdentityController(IdentityDirectory directory) {
        this.directory = directory;
    }

    @GetMapping("/users")
    ResultPage<IdentityDirectory.User> users(@Valid @ModelAttribute CatalogPagination page) {
        return directory.users(page);
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    IdentityDirectory.User createUser(@Valid @RequestBody IdentityDirectory.NewUser user) {
        return directory.createUser(user);
    }

    @PutMapping("/users/{userId}")
    IdentityDirectory.User updateUser(@PathVariable @Positive long userId,
            @Valid @RequestBody IdentityDirectory.UserUpdate user) {
        return directory.updateUser(userId, user);
    }

    @GetMapping("/roles")
    ResultPage<IdentityDirectory.Role> roles(@Valid @ModelAttribute CatalogPagination page,
            @RequestParam(required = false) @Size(max = 120) String q) {
        return directory.roles(page, q);
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    IdentityDirectory.Role createRole(@Valid @RequestBody IdentityDirectory.RoleWrite role) {
        return directory.createRole(role);
    }

    @PutMapping("/roles/{roleId}")
    IdentityDirectory.Role updateRole(@PathVariable @Positive long roleId,
            @Valid @RequestBody IdentityDirectory.RoleWrite role) {
        return directory.updateRole(roleId, role);
    }

    @GetMapping("/permissions")
    List<IdentityDirectory.Permission> permissions() {
        return directory.permissions();
    }

    @GetMapping("/users/{userId}/grants")
    List<IdentityDirectory.RoleGrant> grants(@PathVariable @Positive long userId) {
        return directory.grants(userId);
    }

    @PostMapping("/users/{userId}/grants")
    @ResponseStatus(HttpStatus.CREATED)
    IdentityDirectory.RoleGrant grant(@PathVariable @Positive long userId,
            @Valid @RequestBody IdentityDirectory.GrantWrite grant) {
        return directory.grant(userId, grant);
    }

    @DeleteMapping("/users/{userId}/grants/{grantId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@PathVariable @Positive long userId, @PathVariable @Positive long grantId) {
        directory.revoke(userId, grantId);
    }
}
