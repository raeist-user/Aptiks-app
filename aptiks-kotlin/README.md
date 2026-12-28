# Aptiks in Kotlin

- `server/`  Ktor server (accounts, matchmaking, bots, six games) on MongoDB
- `android/` Jetpack Compose app

## 1. Deploy the server on Render
1. Push this folder to a GitHub repository.
2. In Render: New > Blueprint, pick the repository (it reads `render.yaml`).
3. Enter `MONGO_URI` and `JWT_SECRET`. Use the SAME values as the Node server to share accounts.
4. In MongoDB Atlas, allow Render's outbound IP addresses under Network Access.

Free Render services sleep after 15 idle minutes and take about a minute to wake.
The region in `render.yaml` is Singapore; change it to match where your database is.

## 2. Build the app
1. Put your Render address in `android/gradle.properties` (`SERVER_URL=`).
2. Either open `android/` in Android Studio and press Run, or push to GitHub and download
   the APK from the "Build APK" action.

The debug APK is for testing. The Play Store needs a signed release build.

## Test the game rules
`gradle -p server simulate` plays every game to the end.

## Not converted yet (keep using the Node site for these)
Friends, parties and invites, direct messages, forums, staff panel, password reset and change,
username and email change, profile editing, avatars, other players' profiles, accepting updated terms.

## Behaviour differences from the Node version
- Wiki Race shows each page as a list of links, fetched by the server.
- The globes are drawn by new Kotlin code and look simpler than the originals.
- Random numbers and bot names differ slightly.
