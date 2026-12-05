# Utopia 2D web tile engine

Utopia is a 2D tile engine for the web that can be used as a platform for web game development or AI exploration. Utopia is written in Javascript for the front-end, and in Java+SpringBoot for the back-end. Utopia's philosophy is:

1. To provide an instant game experience for the visitor with little to no wait time, and no need to create an account or sign-up.
2. To leverage AI to create an extremely immersive and flexible game experience.

![Screenshot!](/screenshot.png)

## Features

* Supports smooth scrolling of a very large map. The map is loaded on-demand  to remove the need to wait for the entire map to be loaded.
* Supports only showing the part of the map that a visitor has explored.
* Supports remembering visitors' map traversal and last location and direction.
* Supports multiple avatar images.
* Supports building up the map by overlaying multiple tiles.
* Supports movement by arrow keys, touch or mouse click. The latter two uses a path finding algorithm to negotiate to the selected point.
* Supports full screen mode.

## Future Improvements

Future improvements could include:

* Better API support to integrate and train AI agents.
* AI model to translate commands into acions.
* AI model to translate map into scene descriptions.
* Support for NPCs and animals.
* Map creator.
* Freely available, high quality game assets such as avatars and tiles.
* Multi-player
* ...

## How To Build

To build you will need Maven and JDK 17+.

You can build with the following command:

    mvn package
    
or

    mvn package -Pproduction

Pass `-Pproduction` to build the production front-end bundle. The default
build includes development front-end symbols.

## How To Run

Build as above.
The application uses a local H2 database by default. Its data is stored in
`./utopia.mv.db` relative to the directory where the application starts. The
database schema is created automatically on first run.

    java -jar target/utopia.jar

Set `UTOPIA_AUTHORISATION_TOKEN` at runtime to authorize requests that change
game assets. Without a token, those requests are rejected:

    export UTOPIA_AUTHORISATION_TOKEN=your-secret-token
    java -jar target/utopia.jar

Spring Boot configures HikariCP for both H2 and PostgreSQL. To use PostgreSQL,
select its profile and provide the connection settings:

    UTOPIA_DATABASE=postgres UTOPIA_DATABASE_HOST=localhost \
      UTOPIA_DATABASE_PORT=5432 UTOPIA_DATABASE_NAME=utopia \
      UTOPIA_DATABASE_USER=utopia UTOPIA_DATABASE_PASSWORD=secret \
      java -jar target/utopia.jar

Spring Boot creates the schema on startup for both H2 and PostgreSQL. The SQL
files are in `src/main/resources/database/`; they can be applied again on later
starts. Database credentials are supplied at runtime, not through Maven settings.
To start over with H2, stop the app and delete `utopia.mv.db` from its working
directory.

### Configure 

Once running with `UTOPIA_AUTHORISATION_TOKEN` set, you can upload the example
assets and map with the following script in a second terminal (requires
[curl](https://curl.se/)):

     export UTOPIA_AUTHORISATION_TOKEN=your-secret-token
     cd example 
     sh configure.sh localhost:3030 "$UTOPIA_AUTHORISATION_TOKEN"

### View 

You can then visit <http://localhost:3030> in your browser.
