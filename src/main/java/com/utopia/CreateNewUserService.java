package com.utopia;

import java.util.logging.Level;
import java.util.logging.Logger;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

/**
 * Create new users.
 */
@RequiredArgsConstructor
@Service
public class CreateNewUserService
{
    private final UserService userService;
    private final AvatarService avatarService;
    
    private final NameGenerator nameGenerator = new NameGenerator();
    
    public User create() {
        final String name = nameGenerator.generateName();
        // @todo Should check this is traverseable.
        // @todo Create new users in different locations?
        final int x = 6;
        final int y = 6;
        final String direction = "east"; // @todo Create direction enum.
        final long avatarId = avatarService.getRandomUserAvatarId();
        return userService.createNewUser(name, x, y, direction, avatarId);
    }
}
