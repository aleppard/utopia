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
    private final MapService mapService;
    
    private final NameGenerator nameGenerator = new NameGenerator();
    
    public User create() {
        final String name = nameGenerator.generateName();
        // @todo Create new users in different locations?
        final int[] spawn = mapService.findSpawnLocation();
        final String direction = "east"; // @todo Create direction enum.
        final long avatarId = avatarService.getRandomUserAvatarId();
        return userService.createNewUser(name, spawn[0], spawn[1], direction, avatarId);
    }
}
