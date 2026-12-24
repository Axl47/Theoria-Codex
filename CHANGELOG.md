# Changelog

## [Unreleased]

### Added

- While posts wait in Up next, the Viewer shows an Up next chip with their count beside Similar. Tap it to see, reorder or remove them without leaving the post.
- Swipe down on a For You or Triage card to hide its artist, or its poster on sites that name no artist, next to the tags to hide. Linked creators are hidden together. Hidden tags lists the creators you hid, and backups keep them.
- While chapters or episodes are queued for download, a ring beside the Series tab's Settings button fills as they finish. Tap it for Downloads, which lists the whole queue across series in the order it will download, and lets you cancel one or all.
- Search by description: in Library search, type what a picture shows, such as "umbrella in the rain", and press Search to see your saved and liked posts that look like it, best first, offline. It needs the optional description model (155 MB) from Settings › Picture tags, which describes your Library's pictures while the phone charges.
- Swipe down on a For You or Triage card to hide its artist, or its poster on sites that name no artist, next to the tags to hide. Linked creators are hidden together. The Hidden tags list in Filters is now called Hidden, because it lists the creators you hid too. Backups keep them.

### Changed

- The Inbox groups what is new under Followed, Searches, Series and Anime. Tap a heading to collapse it; it stays that way.
- The app asks to send notifications once if you follow or saved something before it could, and no longer asks while Check for updates is off.
- An episode shows black while it loads, instead of the anime's cover.

### Fixed

- With the phone sideways, holding a card or the Viewer's save button shows every Codex and More. They were cut off at the edge of the screen or hidden behind the card.
- With the phone sideways, short swipes on a For You or Triage card count again. A swipe could light up a Codex or a tag to hide and then do nothing when you let go.
- Post info and other menus no longer keep bouncing after you swipe up on them with the phone sideways.
- Turning the phone sideways with a post's info open keeps its tags readable: the tag search folds away.
- With the phone sideways, Save to Codex no longer sits under the navigation buttons or the camera.
- A big GIF in the Viewer no longer creeps forward a few frames at a time on a slow connection: when it runs out, it waits until 1.5 seconds more have arrived, or the end, and shows the loading spinner meanwhile.
- GIFs and Pixiv animations download faster and more steadily when other posts from the same site are loading, on sites that sent everything over one connection.
- GIFs in a feed start sooner: a card asks for its GIF right away instead of after its still picture, and on Wi-Fi the next few GIFs load once the ones on screen are done.
- GIFs larger than 8 megapixels, up to 12, now have a timeline and can be sought in the Viewer.
- Downloading chapters or episodes from a series' menu now starts the ones an automatic download was keeping for Wi-Fi, and Next unread no longer skips them.

- A post that could not be kept offline when you saved it stays listed in Transfers with Retry after you save other posts or restart the app, until it is saved. Before, saving the next post made it disappear and it was never tried again.
- Posts you add to a Codex kept offline are saved offline too, even when every earlier post in it failed. Before, they were skipped until one had been saved.
### Added

- Swipe down on a For You or Triage card to hide its artist, or its poster on sites that name no artist, next to the tags to hide. Linked creators are hidden together. The Hidden tags list in Filters is now called Hidden, because it lists the creators you hid too. Backups keep them.
- While chapters or episodes are queued for download, a ring beside the Series tab's Settings button fills as they finish. Tap it for Downloads, which lists the whole queue across series in the order it will download, and lets you cancel one or all.
- Search by description: in Library search, type what a picture shows, such as "umbrella in the rain", and press Search to see your saved and liked posts that look like it, best first, offline. It needs the optional description model (155 MB) from Settings › Picture tags, which describes your Library's pictures while the phone charges; until the model is published there, Settings says it is not available yet and Library search works as before.

### Changed

- Subtitles in episodes keep a small gap above the bottom of the video. They still move up when the controls show, now without changing size, and signs and songs that a subtitle file places stay where it puts them. Clips you save match.
- Filters lists the lanes you snoozed today, dimmed, after the rest of your For You mix. Tap one to wake it before tomorrow.
- Re-test in Settings › Sites now asks a site that said "too many requests" once more, and unblocks it if the limit is over, instead of making you wait out the time.

### Fixed

- The loading circle shows from the moment an episode opens. It used to appear only once the episode's address was found; other videos that need a look-up before they play had the same gap.
- A big GIF in the Viewer no longer creeps forward a few frames at a time on a slow connection: when it runs out, it waits until 1.5 seconds more have arrived, or the end, and shows the loading spinner meanwhile.
- GIFs larger than 8 megapixels, up to 12, now have a timeline and can be sought in the Viewer.
- Downloading chapters or episodes from a series' menu now starts the ones an automatic download was keeping for Wi-Fi, and Next unread no longer skips them.
- A post that could not be kept offline when you saved it stays listed in Transfers with Retry after you save other posts or restart the app, until it is saved. Before, saving the next post made it disappear and it was never tried again.
- Posts you add to a Codex kept offline are saved offline too, even when every earlier post in it failed. Before, they were skipped until one had been saved.
- Back in Settings, Sites and Extensions always returns to the page you came from. It used to skip to the Settings or Extensions home from some pages.
- Undo for a removed site still works after you open another site and come back.
- A cancelled or unreadable file under Compare stats leaves you on the page you were on.
- Tapping a tab just as another screen slides in over it now takes you to that tab. The tap used to be ignored.
- Closing a post after unlocking the app returns it to its card again.
- A saved search opened from the Inbox still shows as saved in Search when it was saved with another sort, and saving it again no longer adds a second one.
- The page between chapters no longer says chapters are missing next to an entry that is a whole volume, as MangaDex and Madokami can list.
- For You no longer stays on "No recommendations yet" the day after you snooze every lane: it plans again when you return.
- When the lanes left after a snooze run out of posts, For You goes on with other interests instead of ending.
- Animated only, the length filter and the other feed filters no longer hide a picture when the copy on its card doesn't match but another copy does. The matching copy takes the card's place, in Search, creator pages, the live Codices, the Viewer and Swipe.
- Following a creator no longer marks posts New that their page already showed as copies on one card.
- A post that was already listed when you saved a search or followed a creator, and that you have since scrolled past or opened, no longer shows as New when another saved search or followed creator finds it.
- A post you opened from Search no longer turns New again when loading more results finds a copy of it.
- The "new" count on Library's Followed and Searches shelves matches the posts Swipe new will show you. It no longer counts posts the shelf's filters hide or that it has not loaded.
- A related post that is the same picture as one already in the feed no longer appears as a second card.
- Pages of galleries, such as nhentai and Hitomi searches, show their cards sooner.
- A tall page in the vertical reader stays sharp when its post refreshes while you read it.
- Very tall pages above the one you are reading no longer shift the page as they load.
- When an anime's episodes are regrouped into seasons, progress from an episode you are watching, a switch to another extension and a restored backup now reach the episodes listed now, so Continue is right. Yearly statistics no longer count those episodes twice.
- Opening a series you follow from Browse or search keeps its author, genres and cover when its page can't refresh. A webtoon recognised by its genre no longer opens as right-to-left pages.
- A video, GIF or Pixiv animation in a grid that fails to load because the site is busy or the connection drops tries again by itself while it is on screen, instead of staying still until you open and close a post or scroll away.
- Seeking a video again before it has caught up starts from the new spot at once, instead of first waiting for the earlier spot to answer.
- After a restart, a "too many requests" wait on a shared host such as google.com no longer also blocks its other sites, such as videos on drive.google.com.
- When Android closes the app in the background, Search comes back with the tags and sites of a Select several search, and a saved search you were editing still offers Update instead of Save.
- When filters hide the first posts of a search, opening the app shows the newest posts at the top. They used to go below the old ones as if you had scrolled.
- Back inside a group of the source picker, such as R34 or Custom, returns to the list and keeps the sites ticked in Select several. It used to close the picker.
- Tags on Iwara and rule34.paheal.net no longer show a small number that looked like a post count but was only how often the tag appeared on one page.
- When a source is slow or fails to answer, a post's tag counts load the next time you open its tags instead of staying blank for a minute.
- On Hitomi, the rule34video sites and Safebooru-style sites, a post with many tags shows the tag counts that arrived in time instead of none.
- When Similar has found some posts and its next search is slow, it shows those posts after 12 seconds instead of failing.
- Similar on Danbooru and on Safebooru-type sites you added no longer turns into the artist's posts, or posts that share only an upkeep tag such as check_commentary.
- With Animated only on, For You's related posts and the Viewer's Similar trail are searched as animated posts, instead of searching everything and hiding the stills.
- Find in Series also appears for series tags on Safebooru-type sites.

## [2.4.0] - 2026-12-24

### Added

- Reading a series or gallery in landscape can show two pages side by side: pick Two pages, or Cover alone to start the pairs at page two, in the page overview. Wide and moving pages stay on their own.
- Library's Followed and Searches shelves open on the posts they showed last time, while new posts load. Once loaded, the new posts replace them. If you have already scrolled the row, the posts you were looking at stay in place and the new ones come after them.
- A page between chapters names the one you finished and the next one, says when chapter numbers are missing between them, and says when there is no next chapter.
- Hide watched in a creator page's Filters hides the posts you have already watched.
- Choose the languages you read under Languages on the Extensions page. Get extensions shows them as your languages, and extensions you turn on from then on start with them on; the ones already on keep theirs.
- Check on Wi-Fi only, under Check for updates in Settings, holds the background check for series, followed creators and saved searches until you are on an unmetered network.
- Tap the left or right edge of a multi-page post to turn its page, as in series chapters. On moving pages a tap still shows or hides the controls.
- Play next and Add to queue are in the post menu. Open Up next to change the order or remove posts. The Viewer thumbnails follow the queue, including posts from other sources; after it, the Viewer goes on with your feed. The queue lasts until the app closes.
- Play in a Codex's actions, in a For You lane's menu, or when you hold a saved search or its chip in Search, plays it hands-free: stills stay for five seconds, GIFs, animated WebP and Pixiv animations loop for at least five seconds, and videos play through, every page of a multi-page post included. Anything that can't play is skipped, and it keeps going in picture-in-picture. Pausing, pressing the picture, swiping or Back stops it.
- Smart Codices: tap Save while filtering in Library search to keep those filters as a Codex that fills itself. Posts that match the tags, Picture Tags, creator, source, language, animated-only or full-color filters join it as you like, save and tag them, offline too, and it opens in the Viewer like any Codex.
- Smart Codex of look-alikes in a post's menu on Library and Codex grids makes a Smart Codex of the saved posts whose pictures look most like that one, once picture analysis is set up.
- Change a Smart Codex's rule from its own page: its tag chips and Filters edit the rule directly, and the Look-alikes chip removes the picture match. Smart Codices are marked on their Library tile, are kept in backups, and are never offered as save targets or for Remove, Clean, Share, Download or offline copies.
- Hold a series tag on a post (series tags on Hitomi and nhentai, copyright tags on Danbooru- and Gelbooru-style sites) and choose Find … in Series to search your installed manga and anime extensions for it. On Danbooru- and Gelbooru-style sites, Save for those tags is in the same menu.
- Find art in a series page's menu opens Search across your sites with the series title typed in, so its suggestions show the right series tag.
- Look up in a chapter's or episode's info sheet sends the page on screen or the current frame to the same on-device look-up as a shared image: copies already in your Library, and searches by its predicted tags. The picture never leaves your phone.
- For You now favours what you did lately: likes, saves and searches fade over about two months, so a tag liked three times lately now scores higher than one liked ten times six months ago. Two things can still blur it: undated saves, and the random variety that can swap two close interests.
- Hold a lane's pill or its chip in Filters to see less of it until you say otherwise, without hiding the tag; its chip in Filters then shows a mark. It applies to the cards still to come.
- Snooze for today, in a For You lane's menu, stops that lane until tomorrow without hiding a tag. Cards it already dealt stay, and For You goes on with your other interests, or with popular tags when none are left.
- For You adds a lane for an interest you liked or saved often months ago but not lately, with new posts for it. Hide its tag to stop it.
- Stills only in For You's Filters shows pictures without animation, next to Animated only.
- More like this Codex, in any Codex's actions, on the Followed and Searches pages and as More like this behind ⋮ on their Saved shelves, starts a For You lane from the tags of the posts it shows, ordered by how much their pictures look alike when it is a saved Codex.
- Tap the Viewer title to revisit earlier trail steps. Save search and Open in Search sit beside the title. Back from Search returns to the same trail or series page.
- Choose Select several to search a group of sites without changing your defaults. If only some sites respond, tap the source count to retry the ones that failed.
- Followed creators and saved searches are now checked in the background together with your series, and the Inbox button in Library › Saved lists everything new in one place, with a single "New posts" notification for creators and searches.
- Share an image from any app to Theoria Codex, or use Search by image in Search, to see the copies already saved in your Library and search every site, or one, using the picture's predicted tags. The image never leaves your phone; only the tags you pick are searched.
- Share a Custom Site from its page in Settings → Sites & accounts as a Theoria link; opening it on another device fills in the add form so you can check and add the site, without ever sending your API key or headers.
- Search your whole Library at once from the search icon in Library › Codices: every saved and liked post of the active profile, filtered by tags, creator, source and animated-only, offline.
- Filtering a Codex by tags also matches its posts' on-device Picture Tags, Pixiv's English tag translations and creator names, so sparsely tagged or Japanese-only Pixiv, Iwara and Custom Site posts can be found with English words.
- Similar in Library: open the saved posts that look most like the one you're viewing, across every source, from the info sheet's More menu or by holding the Similar chip on a Trail. Each saved translation of a gallery is shown.
- Similar and More like this now work on every source, Custom Sites included: where a source has no related posts of its own, they search for the post's rarest tags. When the Similar chip finds nothing online, fails, takes too long or you're offline, it opens your closest saved look-alikes instead, once picture analysis is set up. A picture that hasn't been analysed yet may need a connection first.
- When a like or save in For You finds fewer than two similar posts, posts from the same creator make up the difference.
- Swipe through a Saved shelf's new posts with the swipe button in its heading, and use Sort unfiled on the Likes page to file liked posts that are in no Codex, with suggested Codices as drop targets. Both reuse Swipe, with Undo. Swiping a like left there leaves it unfiled; it is not offered again until only such likes remain.
- Library reopens your last section even when there are new posts. History shows up to three galleries, chapters or episodes in progress from the past two weeks. Hide one without losing your place, or tap it to resume.
- Link a creator's profiles across sources from ⋮ › Linked profiles on a Creator page. A linked creator opens one page with their posts from every profile, newest first, follows and unfollows as one, and shows as one entry in Followed with one new-post count. Unlinking separates the profiles again, and links are kept in backups. The Share icon on a Creator page moved into the same ⋮ menu.
- Download anime episodes from the Series page, the Following tab's hold menu and the download menu (Next 5 unwatched, All unwatched, All), at your Download quality, with the subtitle files the source offers. If one of the source's streams is down, the next one is used. A downloaded episode plays offline, even with its extension disabled, shows under Offline in Library as episodes offline, and counts in the storage chart. Switching the anime's source deletes its downloaded episodes, after a warning.
- An episode download cut off by a lost connection, an expired link or the app closing picks up where it stopped instead of starting over, unless the source changed the file. What is already downloaded counts in the Offline total, and is deleted when you cancel the download.
- Downloaded episodes keep every audio track and the subtitles built into the stream, not only separate subtitle files, so you can switch between them offline. An episode whose sound is a separate track can now be downloaded.
- An anime you follow can download its new episodes by itself, on Wi-Fi and other unmetered networks: turn on Download new episodes in its page's download menu. A download you start always goes first, and an episode it interrupts continues afterwards from where it stopped.
- Anime whose extension splits them into seasons now open instead of saying seasons aren't supported. The episode list's header names the season and switches between them, each season keeps its own episode progress under one follow, and the download menu acts on the season you're viewing. Anime you were already following keep what you watched when their extension starts listing seasons, as long as it keeps each episode's address; their downloaded episodes don't carry over.
- Shelves for followed series: hold a series in Following, or use ⋮ › Shelves on its page, to put it on your own shelves or make a new one, then tap the shelf's chip in Following to see only its series; hold a chip to rename or delete it. Shelves are kept in backups.
- Importing a Mihon, TachiyomiJ2K, Aniyomi or Anikku backup turns its categories into shelves.
- When a chapter is released by several groups, pick the group you prefer under Group in a Series page's Sort & filter: the list then shows one copy of each chapter, and Continue, downloads and the reader use that group's copy.
- Tap the left or right edge of a series chapter to turn the page; the centre shows or hides the controls, and a tap while the controls are showing only hides them.
- A one-page chapter now has the page overview, so its reading mode can be changed.
- When a video can't be read, the Diagnostics failure log and Media timing say what the site sent instead: its status, content type and whether it was a web page, an image or a cut-short video.
- Creator links from Danbooru, AIBooru, Iwara and nhentai, and from Danbooru-type sites you added, now open the creator's page in Theoria, as Pixiv, Gelbooru and Hitomi links already did.

### Changed

- A source that asks you to wait a few seconds after too many requests is tried again after those seconds, not ten minutes. Too many requests to a shared site such as Google no longer holds back other Google sites an extension uses.
- A heart on Search, Creator, History, Saved or Codex cards, or in the Viewer, now fills the moment you tap it, as it already did in For You, and the post's hold menu shows the same state at the same moment.
- Series whose extension no repo lists are grouped under their source's name in Missing extensions, also after the extension is removed. Importing a Mihon or Anikku backup names the sources it lists.
- Tapping a source in the Series tab's search opens its results as their own screen without the bottom bar, like genre results. Back returns to the search, and the results are kept if Android closes the app in the background.
- With many downloaded chapters or posts, opening the Viewer right after launch no longer waits for the app to re-check every download, and the Offline total, Codex offline rings and Series download states show at once.
- A feed standing still while its videos play now refreshes the screen 60 times a second instead of 120, so it does about half the drawing; touching the screen brings back the full rate at once, and videos play as before.
- A creator page's account details, bio, tabs and tag chips now scroll away with its posts, and its top bar hides as you scroll down and returns as you scroll up. In landscape the bio sits above the posts instead of behind a Bio button. Continue loading and a page that failed to load now show at the end of the posts, and an empty or failed page scrolls when its header is tall.
- A long creator bio shows three lines with More, and Less once opened, as series descriptions do; a short one is no longer tappable.
- Tapping a genre on a series page opens the results on top of it, so Back returns to the page where you left it.
- On a slower connection, feed videos that scroll into view start a little sooner while the ones already on screen are still loading.
- For You: after liking or saving many cards inside a focus, the Mix adds similar posts for the last three only, once you return to it, instead of for every one.
- GIFs you scroll back to are loaded again far less often: up to 256 of them, 512 MB in all, stay on the phone, up from 64 and 128 MB.
- Touching a gallery that will open on a saved video page starts connecting for that page, not only for its first one.
- Saving a Pixiv animation as a video finishes faster, with the same picture and timing.
- Hitomi searches that narrow results with several tags or excluded tags load each page faster.
- Clearing History while a source filter is active now asks for confirmation before clearing all sources.
- The Viewer's controls and playback menu hide five seconds after your last touch, key press or mouse movement, so they no longer disappear while you use a keyboard or mouse.
- The Viewer's playback mode that moves to the next post when one ends is now called Next post, so it isn't confused with the new queue.
- The Settings row that sets how often Theoria checks for new chapters is now Check for updates, under Sources, because it also covers followed creators and saved searches.
- Updates you have not opened for 30 days after three notifications stop notifying and collect in one Skipped notification and in the Inbox, where Resume updates turns them back on; a return after 60 quiet days always notifies.
- Refreshing the Series tab no longer posts new-chapter notifications itself; the next background check does.
- Search is one icon button at the start of every Codex's chip row (Codices, Likes, Followed, Searches and Library search), replacing the Tags chip, and sits in Library › Codices' header as the same button, searching that Codex or your whole Library. Library › Codices' Sort is now an icon.
- Opening or picking a Codex file now asks "Import “name”?" with its post count before anything is saved, and always adds it as a new Codex.
- Animated only set on a Codex's page or Library search now carries into the Viewer, also when you open a post from the Likes, Followed or Searches shelf in Library › Saved, so Similar in Library and other trails opened from there show only animated posts too.
- When several links, Codex files or shared images arrive before you get to them, such as while App Lock is on, only the latest one opens.
- Chosen Codex tag filters stay selected when the Codex no longer has a matching post, instead of being silently removed.
- Save-to-Codex suggestions and the Codex picker now favour Codices whose posts look like the one you're saving, alongside its tags.
- Cleaning a Codex now finds copies of the same picture in your other Codices even when they come from another site or were re-uploaded at a different size. They appear in Review after the exact matches; Remove still removes only the exact same posts. Translations of one gallery are not offered as duplicates of each other.
- Download notifications say Downloading, N downloads failed and N downloads waiting for chapters and episodes alike, and their channel in Android's settings is now called Downloads.
- Delete after reading is now Delete finished downloads, and also removes downloaded episodes you've watched.
- Feed videos and animations start sooner when you open the app, switch feeds or tabs, get new results, or stop scrolling. On Wi-Fi, the videos on the first screen of your last Search start loading as the app opens, and once the videos on screen have loaded, the start of the next few in the direction you scroll downloads ahead. Nothing downloads ahead on metered networks or while a fling is moving. Videos in the Viewer start sooner too, once their first bytes arrive.

### Fixed

- Opening and closing many posts from the same spot in a feed no longer uses more memory each time.
- Search, For You and creator pages keep loading as you scroll after a page that failed is retried, instead of stopping after one more page.
- A Search refresh that fails keeps your posts on screen with the error above them, instead of replacing them with the error.
- Refreshing Search from the top shows the newest posts, instead of leaving them hidden above the first card you were on. If you have scrolled, you stay where you are.
- After reopening the app on For You or Library, a tag you pick in a post's menu lights up, joins your last search and can be searched right away, instead of doing nothing there and replacing that search later.
- Closing a right-to-left series chapter no longer flips it while it slides away.
- A series chapter keeps the reading mode you picked when you come back to it from a creator page or another post, or after switching dark mode, instead of showing the old one for a moment.
- An animated WebP whose cached copy was damaged no longer stays blank in grids and the Viewer: it downloads again the next time it loads.
- Opening a Pixiv post that has been deleted says the post was not found, instead of "Temporary error. Try again."
- Errors from rule34video and rule34gen name the site instead of showing its full web address.
- An offline save stopped by a site limiting requests says so, instead of asking you to check your connection.
- Translations of one nhentai or Hitomi gallery that share a cover each get their own card, and liking, saving or watching one no longer marks the others. A gallery listed on both sites now shows twice.
- Pages in vertical reading no longer jump as the pages above them load, when those pages are already on your phone: downloaded chapters, pages you have read before, and the pages loaded ahead of you.
- nhentai and Hitomi galleries in vertical reading hold their place from the start, before their pages download.
- A For You card whose picture moved keeps its new address, so after a relaunch it shows without failing first.
- A Pixiv animation paused while Pixiv says "too many requests" now starts by itself once the wait is over, without scrolling away and back.
- Followed and Searches: when several copies of one picture are new, they show as one new post, counted once, and seeing it, opening it or swiping it clears every copy. A post whose picture you already saw in another copy no longer shows as new.
- Search and creator pages: swiping through their posts now clears the New mark of each post you decide, also when you had not scrolled to it.
- Search and creator pages: seeing or opening a card that stands for several copies of one picture now clears the New mark of every copy, so the others no longer stay new in the Inbox and Library, and a saved search no longer keeps counting posts you saw.
- An Animated search, in Search or a saved search, no longer drops an animated post because a still copy of the same picture was found first and then hidden.
- Followed and Searches: a card whose picture you already saw as a copy on another site this session no longer shows as new; its Inbox count clears once you scroll past it.
- Search no longer shows a second card for a picture already on screen when a later page, or a search you reopen, lists another copy of it.
- A GIF downloading over several connections no longer fails when the network drops them all at once.
- A profile's Likes Codex no longer offers Rename, which the next like silently undid. Renaming the profile renames it.
- Opening or saving a saved video post again from search no longer replaces its saved video with the site's short preview clip.
- Saving a video from the Viewer before its full version has loaded saves the full video, not the short preview clip some sites list in its place.
- Clearing the media cache no longer reports success when a Pixiv animation's saved frame list could not be deleted.
- A video whose site answers "too many requests" is asked again at most once; the Viewer then switches to another stream when there is one.
- In For You, a post's hold menu no longer shows it unliked while the like you just tapped is still being saved, and a heart you just unliked no longer stays filled until the change is saved.
- A For You like that fails to save after you switch profiles no longer undoes the new profile's choice on the same post.
- Locking the app, or a theme or window change, while a Pixiv sign-in is finishing no longer breaks it.
- Settings no longer offers to connect Pixiv again while a sign-in is still finishing.
- A failed Pixiv sign-in stays visible in Settings instead of turning into "Not connected" after you unlock.
- A post saved for offline just before the phone lost power no longer comes back as a broken copy.
- With App Lock on, a download no longer leaves an Android notification that opens the file without unlocking, whether you start it with the lock on or switch it on while the download runs or after it has finished. On some Android 17 versions, Android keeps the notices of earlier downloads: the finished one says only Download but still opens the file, and the ongoing download notice can keep the last file name.
- With App Lock on, text you copy, such as tags and links or a selection in a search box or any other text field, is hidden in Android's clipboard preview.
- A creator page you left on Favorites reopens on Favorites, at the same spot, when Android closed the app in the background, instead of switching to Uploads.
- Chapter and episode downloads now wait for a site that answered "too many requests" before asking it again, instead of retrying at once.
- A Pixiv sign-in that is finishing is no longer lost when you open a link or share a file before it completes.
- A link still opening no longer appears after you have opened something newer while the app was locked or in the background.
- Adding a repo or installing an extension when the phone cannot save it now says "Not saved. Try again." instead of "Couldn't reach it", and a failed install no longer leaves the extension installed but off.
- After a seek in an episode, a long subtitle line that is still on screen, such as a sign or a song lyric, now shows right away instead of the subtitles staying blank until the next line.
- When your Library can't be read, it says so instead of looking empty, and shows your posts again as soon as a retry reads them, without restarting the app.
- A Pixiv animation whose offline copy is damaged plays again by downloading it, instead of failing every time.
- When an episode ends, the next one now plays from what already loaded in the background instead of loading again.
- A GIF whose connection drops for a moment keeps trying for over a second instead of failing within milliseconds.
- A quick double tap on a series in the Series tab opens it once, so one Back returns.
- When a post's lookup fails and its picture falls back to the small preview, the Viewer keeps showing the lookup error instead of hiding it behind the preview.
- A GIF or Pixiv animation from a host that drops every connection after a few bytes, or sends only a few bytes at a time, now fails instead of loading forever.
- Adding or retesting a custom site that answers "too many requests" now says so and waits before asking it again, instead of trying every site type and calling it an error.
- Saving a Pixiv animation as a video works when its offline copy is damaged: it downloads the animation again for the video instead of failing on every retry. The offline copy is left as it is.
- Saving a Pixiv animation as a video no longer waits indefinitely on a download that has stopped: after two minutes without new data it says the animation stopped downloading.
- Saving a large Pixiv animation for offline use on a slow connection no longer fails after two minutes while it is still downloading.
- An extension setting that takes too long to change now says "Change not saved", and its settings no longer disappear from its page after a slow change.
- Manga and anime extensions now stop asking a site that answered "too many requests" until its wait is over, like the built-in sources, instead of asking again at once.
- Video lengths and Library picture tagging stop asking a site that answered "too many requests" until its wait is over; tagging picks those videos up afterwards without counting them as failed.
- With a length filter on, a feed no longer stops loading more posts when it is handed the same results again.
- A change on the Extensions page or a series' missing-extension sheet (turning an extension on or off, its languages, a source's setting, removing a repo or uninstalling) is no longer lost when you leave while it is still saving. One that cannot be saved says "Change not saved" and is left as it was, instead of closing the app or showing a setting that is gone after a restart.
- A series page keeps its scroll position when you go back to it after Android closed the app in the background.
- Returning to the Series tab, for example through a title search, no longer shows the new search text or listing choice above the previous results for a moment.
- Restoring a backup with "Also apply global preferences" now also restores "Delete finished downloads". When the backup has it on, chapters and episodes finished on this phone or in the backup are deleted the next time the app starts or you close the reader, keeping the last one opened in each series.
- Subtitle delay now works for subtitles that come inside an episode's stream, downloaded episodes included: after a seek, a delay change or a subtitle track switch, the lines that began within the delay are no longer skipped, and a delay that shows subtitles earlier no longer shows them late or drops them right after a seek.
- If the settings file is damaged and reset, profiles that still hold Codices or likes come back, instead of disappearing and making backups fail.
- After such a reset, a renamed Main or Alt profile comes back under its own name instead of Main or Alt, and its Likes Codex keeps that name.
- A feed card whose post turns out to be a video while it is on screen, or a saved video that lists its type but no address, now looks up its video and plays like it does in the Viewer.
- After you return to Wi-Fi, videos in feeds and the ones next to the video you are watching in the Viewer play in the higher quality the next time they start, instead of staying on Data saver.
- Saved GIFs, and GIFs that could not be streamed, no longer skip a frame that has no display time, such as the last one.
- A GIF or video reopened right after leaving it keeps its place in the download queue instead of waiting behind other preloads.
- Hitomi galleries with an animated cover show their thumbnail right away and then start playing, instead of staying blank until the whole animation loads.
- A GIF set to play once, play the next or run in a slideshow no longer moves on before its last frame has appeared.
- Pausing or resuming a GIF that only the Viewer's fallback player can show no longer blanks it for a moment, and pausing or restarting one set to play once no longer counts as finishing it.
- A Pixiv animation edited on Pixiv while the app is open now plays, exports and saves offline instead of failing until the app restarts.
- Followed and Searches: a post that turns new while a sheet covers the grid now stays new until you close the sheet and see it.
- Closing the app just as you save an edited saved search no longer leaves the old search's new-post count on it.
- Restoring a backup over an edited saved search no longer keeps the edited search's new-post count on the restored one.
- Saving a search you already saved no longer adds a second copy, even when History lists it with its sites in another order, and History and Search mark it as saved. Saving it again from the search bar offers its saved name instead of renaming it to its tags. Duplicates you already have stay.
- Very tall comic strips stay sharp in vertical reading instead of going blurry, and large pictures stay sharp there when you zoom in.
- Back from picture-in-picture, the Viewer's rotate and rotation-lock buttons fade in with the other controls instead of appearing at once.
- Opening a GIF or Pixiv animation again right after leaving it no longer pauses for up to a quarter second before it carries on loading.
- Posts a followed creator publishes after you follow them now show as new, even when the first checks of that source fail, on sources that give post dates.
- With a large Library, the Save button in the Viewer suggests a Codex for the first post you open about twice as fast, once the app has been running for a few seconds.
- Leaving a large GIF while it is still jumping to another moment no longer makes the next GIF wait for that jump before it appears.
- Opening a file from another app no longer freezes Theoria Codex while that app is slow to answer.
- Saved and liked posts whose preview failed to load are tried again for Picture Tags and look-alikes a day later, while charging on Wi-Fi, instead of only after the Library next changed.
- A site that answered "too many requests" is still left alone after Android closes the app in the background, until its wait is over, instead of being asked again as soon as the app reopens.
- Importing a backup from an older Aniyomi now brings its extension repos and names the anime sources you're missing.
- With App Lock on, sharing a saved clip from its notification now asks for your fingerprint or screen lock first.
- When you open a post from a search, the Save button in the Viewer suggests a Codex sooner: matching the search against a large Library takes less than half as long.
- Saving a Pixiv animation as MP4 no longer reports success if the file’s index could not be written.
- Long Pixiv animations can be saved as MP4. Saving one of more than about 140 frames, or fewer at high resolution, used to fail.
- A video card that hits a passing video decoder error now starts playing again instead of staying on its still picture.
- Posts brought back with Undo keep their picture tags and look-alike matches, instead of being downloaded and analysed again.
- A Codex, Followed and Searches no longer flash "0" posts in their header while the length filter catches up with a changed list.
- Adding a site no longer fails when one of the checks gets an answer too large to read.
- Custom Sites whose redirects contain spaces or other unencoded characters load instead of failing.
- Rule34Video posts and posts on similar video sites whose page lists very long titles or tags load instead of failing.
- A Custom Site whose address contains an underscore can no longer redirect the app, with your API key, to a different site.
- An extension that took too long to load is tried again when you open Settings › Extensions, instead of staying broken until the app restarts.
- Shared series links now open for sources that identify series by a number or code.
- Reading a series, a chapter whose cover fails to load is no longer looked up a second time while its pages are still on the way.
- Dragging the timeline of a video that can't be previewed, such as a long WebM file without a length, says so at once instead of spinning for six seconds.
- Seeing a new post in the Followed or Searches grid now clears its New mark in both, instead of leaving it new in the other one.
- Hitomi searches that exclude Japanese, or that combine the doujinshi type with another tag, show results again instead of failing.
- New Hitomi searches no longer show newly uploaded galleries that have an excluded tag, or miss new ones with a second tag, after the app has been open for a while.
- The tag sheet on Danbooru and AIBooru posts, and on Danbooru-type sites you added, now shows post counts almost at once. On posts with many tags the counts could be missing the first time.
- After the phone's clock was set back, automatic backup could stop, or delete the backup it had just saved. It could also stop after one backup timed out.
- Settings could show Pixiv as not connected right after you signed in.
- TalkBack now reads a failed search's error aloud when it appears. Before, only For You and creator pages did.
- Closing a post you opened from a creator's page and going Back again at once no longer shows the first Viewer without its controls or ignores the next Back.
- Pressing Back twice quickly in a Viewer that has no card to return to now goes back two screens. Before, the second press was lost. A Back pressed while the Viewer closes for a search, a creator's page or another post now also waits until it is gone.
- In the Viewer, a post that failed to load while you were swiping to it now shows its error, with Retry when it can be tried again, instead of loading forever.
- Back from a More like this post that isn't in the feed you came from now leaves that feed at the post you were on before it. Before, the feed stayed where it was when you opened the Viewer.
- Next post skips a clip that can't play instead of stopping on it, waits while a panel is open, and stops the last clip at its first frame.
- Feed videos could stop loading on sites that send a video in smaller pieces than requested.
- A feed video could play corrupted frames if a site sent the wrong part of the file.
- High-bitrate videos in the feed could pause repeatedly or stop playing altogether.
- Finishing a chapter from one group no longer leaves another group's copy of the same chapter as next: Continue, the reader's next chapter, Next unread downloads and unread counts treat them as one chapter. New-chapter notices and auto-download still treat another group's copy as new.
- A link opened while App Lock is on is no longer lost when you return to the app from its icon before unlocking.
- Importing a Codex file no longer replaces the details of posts you had already saved in other Codices.
- A Codex file that is too large, made by a newer version, or not a Codex file now says which, instead of always blaming the file size.
- Codex files are no longer imported from plain file paths or untyped links, only from JSON files shared through Android's document providers.
- Restored Codex source and language filters are no longer cleared while a Codex is still loading.
- A download on a full phone now fails instead of retrying forever, and its notification says Not enough storage.
- A download asked for while that series or chapter was being deleted is no longer lost.
- A new profile's For You starts from trending tags again, instead of from searches saved in another profile. A saved search shapes a profile's For You once that profile has run it, or has liked or saved a post with its tag.
- Videos whose file leaves their length unknown or damaged no longer show a made-up duration, such as 49 days.
- Some WebM videos that showed no duration now show it.
- The notification for downloads waiting on an extension now appears as soon as that extension is off and goes away as soon as it is back on. Before, it changed only when a download ran, and could stay after the extension was on again.
- When a storage problem interrupts downloading, downloads that had already failed are still reported.
- A download that keeps failing for at least three days now stops retrying and is reported as failed. Before, it stayed queued forever. One that waits for an extension you turned off stays queued.
- If the app closes in the middle of switching a series' source, the old source's downloads are now removed at the next start. Before, they stayed and kept taking up storage.
- Codex covers in the Library appear and update sooner when you have many saved posts.
- Adding a tag to a trail in landscape shows many suggestions at once instead of only one.
- A Codex you're deleting no longer shows as "Saved in" on the Viewer's Save button, and can't take a quick save while the delete can still be undone.
- Save suggestions learn from a save only when it succeeds, including one you leave before it finishes.
- Save suggestions on a Viewer brought back after Android closed the app are ranked by your search again.
- Showing the Viewer's controls now fades every part in place; the slideshow and rotate buttons no longer slide up while the rest fades.
- Choosing a page in the page overview now closes the overview and shows that page, instead of leaving the overview open.
- A picture that opened before its post finished loading now sharpens to the full size, instead of staying at the smaller one.
- A video you paused in the Viewer stays paused when its post finishes loading.

## [2.3.0] - 2026-12-05

### Added

- Revisit your year in Stats with a profile-scoped Yearly Recap covering time in app, an interactive saving rhythm and archive view, media mix, expandable top Codices, visual most-revisited and top-sources showcases (opening as swipeable Viewer lists), distinctive tags and seasonal shifts, clickable top creators with source icons, top-10 manga and anime highlights (including estimated anime watch time from episode lengths), and a screenshot-ready summary card with a Hide artwork toggle.
- Yearly Recap appears as a prominent card at the top of Stats in December and January and tucks quietly into a Yearly recaps row at the bottom of Stats the rest of the year.
- Share and compare year-scoped stats files (with an optional recap highlights toggle that recalculates from the Codices and posts you leave in) side by side with a friend for the same year.

### Changed

- Usage statistics (time in app, opens, watches, searches, tags, and Codex activity) are now tracked separately per profile and per calendar year, preserving existing 2026 stats cleanly before 2027 begins.
- Removing a profile now also removes its usage statistics and thumbnails no longer used by remaining profiles.

### Fixed

- Cancelling a Pixiv animation save stops it instead of still adding the video to your gallery.
- Scrolling away from a video that stalls while preloading no longer holds up loading of the next videos.
- Feed scrolling no longer pauses on repeated mobile-data checks.
- Long browsing sessions use less memory.
- Old visual search model files are removed after an update instead of taking up storage.
- Sharing stats no longer includes unchecked profiles' overall time, counts, or shared system Codices (Saved, Followed, Saved Searches), and comparing stats now compares against the active profile.
- For You tag recommendations and Search tag suggestions no longer mix watched or searched tags from another profile.
- Upgrading or restoring legacy statistics when the original main profile was deleted and replaced by an imported profile now preserves and recovers app-wide usage totals onto the primary profile.
- Animated WebP previews (such as animated Hitomi galleries) no longer get replaced by a static AVIF fallback after starting to play.
- Voice Access and Switch Access no longer target tab header controls that have scrolled out of view.
- TalkBack reads the like button on feed cards as an on/off toggle.
- Overlay labels on feed cards and trail chips no longer clip at large font sizes.
- Back on a tab no longer triggers actions belonging to another, hidden tab.
- Followed series covers stay still while Series checks for updates.
- Swiping cards in triage and dragging to save targets stays smoother during the drag.
- A GIF or Pixiv animation download that hits a brief server error or rate limit now retries instead of failing.
- A GIF or animation downloaded again while still on screen stays cached after the app restarts instead of downloading once more.
- A Pixiv animation cached just before the app closed now plays offline after a restart instead of needing a sign-in and network.
- Still pages in Hitomi galleries tagged animated load like other stills, with a quick thumbnail first and no space held for a video timeline.
- Rule34Video and Rule34Gen cards take their video's shape instead of a square.
- nhentai cards load a lighter cover image first instead of the full first page.
- A sudden power loss while saving no longer leaves saved searches, reading positions, or offline download details empty on the next launch.
- A Viewer post whose lookup failed now shows its error instead of hiding it behind the post's thumbnail.
- The Viewer no longer hands oversized or damaged GIFs, whether downloaded, saved offline, or opened from another app, to its unbounded GIF decoder; the standard image player tries them instead.
- A GIF the Viewer cannot play no longer gives its post a wrong length; the length now comes from the version that plays.
- Opening and swiping to GIFs in the Viewer no longer stutters while their cache is opened or warmed.
- A post closed right after it opens in the Viewer still shows up in Recents and counts toward Stats.
- With App Lock on, download, update and clip notifications, and post downloads in the system download list, no longer show series, episode, clip or file titles, and turning App Lock on clears titled notifications already showing.
- The Add Repo dialog now shows the whole address, wrapping long ones, with the site it really points to on its own Host line.
- Extension repos and their downloads are refused unless every address they lead to is https, including redirects.
- Iwara videos open again when Iwara's file list has to come through the mirror.
- An anime episode whose servers are dead no longer leaves later episodes stuck on "No server answered in time".
- An extension that stops answering while browsing, searching, or opening a series or chapter now fails with a timeout after two minutes instead of loading forever.
- Covers from removed or unknown extensions no longer make every installed extension load, and covers scrolled away stop waiting for their extension.

## [2.2.0] - 2026-12-03

### Added

- Share a series, a chapter or episode, or an exact page or timestamp as a link. It opens that series in Theoria Codex with the shared chapter or episode highlighted, or a download page on devices without the app.
- Opening a shared chapter or episode of a series you have already started leaves your reading and watching progress as it was.
- If the series' extension isn't installed, its page offers to get it or to search other sources for the same title, keeping the shared chapter or episode.
- Share an extension repo from the Repos page. Opening the link offers to add it.

### Changed

- The app opens on your last tab without waiting for the update check.
- App updates now download first and install when you tap Install. If you close the update window the download keeps going while the app is running, and a finished download is still there after a restart.
- What's New in Settings opens right away, even offline.
- What's New can check for updates and download, cancel, retry or install one, including one you skipped or postponed.
- After you allow installs from Theoria Codex in Android's settings, tap Install to continue.
- Episodes start playing as soon as one server has a stream, instead of waiting for every server. Servers that answer later join the stream list without interrupting playback. A server you picked yourself is still waited for.
- The next episode loads in the background before the current one ends, earlier when you watch at a faster speed, and plays on without loading from scratch.
- The Viewer's Save button already names the right Codex when you swipe to the next or previous post, including after you swiped with the controls hidden, instead of showing the last post's Codex while it catches up. Suggestions also work out faster with a large library.
- With a large library, the Save button names the right Codex much sooner after you open a post.
- GIFs in the Viewer start playing while they download, instead of showing a still frame until the whole file has arrived.
- A slow or stuck GIF download no longer delays other GIFs from loading.
- Pixiv animations start playing before they finish downloading.
- A Pixiv animation you swipe to before it has preloaded now downloads ahead of the others.
- Pixiv animations visible in a feed start downloading together instead of three at a time.

### Fixed

- A GIF in the Viewer keeps its thumbnail until it appears, instead of flashing blank for a moment first.
- A GIF whose download arrived damaged is downloaded again the next time it loads, instead of failing to play for up to a day.
- When a post in the Viewer can't load because its source needs browser verification, the error now offers Verify in browser and reloads the post once you pass, instead of sending you to Settings or Search to verify.
- Tapping Retry in the Viewer while a source still needs verification keeps showing the verification prompt, instead of replacing it with an unrelated source error.
- Update checks reuse the saved release list and wait when GitHub asks them to, instead of asking again on every launch.
- An update that fails to download or fails its check stays on screen with Retry, and if the installer can't be opened Install stays available.
- A downloaded update is checked again right before every install, so a damaged or mismatched file is removed instead of being handed to the installer.
- The notes shown after updating are no longer lost when Android closes the app while installing.

## [2.1.0] - 2026-11-28

### Added

- Clip in an episode's ⋮ menu saves up to a minute of it as a small video, with the subtitles you're watching burned in. Drag the handles on the strip to pick the part, which plays on repeat, then tap Save. The clip encodes in Downloads, keeps going if you leave the app, and can be shared from there or from its notification.
- Saved downloads have Share in their menu.
- Pull down on Library's Saved page, or inside Followed or Searches, to check for new posts, with the same pill as Series.
- Size and delay in an episode's Subtitles sheet opens a small panel over the playing video where you can make subtitles bigger or smaller and shift them earlier or later in tenths of a second without the video stalling, holding a button to keep stepping. The size is remembered for every video; the delay lasts until you close the Viewer, carrying across episodes. Clips burn in subtitles at the size and delay you set.

### Changed

- New posts on the Saved page's Followed and Searches shelves are marked New on their cards, as they are inside. Opening Followed or Searches, a followed creator's profile or a saved search's results clears a post's mark only once its card has been mostly on screen, or when you open the post, so posts you never scrolled to stay New.
- Episodes no longer show the thin progress line under the video; other videos keep it.
- Dragging a For You card onto a Codex and then easing back down keeps that Codex picked instead of switching back to the top suggestion, as long as you stay past the save distance. Hide tags work the same way.

### Fixed

- A post you had already seen no longer shows as New again after a creator or saved search gets many new posts.
- Swiping back to a video post you already watched shows it, and its timeline, where you left off during the swipe, instead of its thumbnail and 0:00 followed by a jump to that point once the swipe settles.
- A video or episode you swipe back to shows the frame you left it on until it plays, instead of its thumbnail or a moment of black. One you last watched before opening the Viewer stays black while it loads.
- A post opened from a feed closes back into its card after you open another post from the creator's profile and come back, instead of vanishing at once.
- With Instant Seek on, tapping or dragging the timeline of a short looping video shows the frame at that point instead of the video's first frame.
- With Instant Seek off, dragging the timeline of a short video previews the frame near your finger and plays from there when you let go, instead of restarting the video.
- The timeline preview no longer stalls and then shows "Preview unavailable" when you drag close to where it last showed a frame, or on videos with a low frame rate.
- A search with Today, 7 days, 30 days, 90 days or 1 year now always covers the days before you run it. Saved searches, Recents, the Searches collection and new-post counts used to stay stuck on the days before you chose the filter, and the filter showed as dates. A saved search made before this update keeps its old dates until you edit it and pick the filter again.
- Large GIFs in the Viewer start sooner. The GIF you're looking at no longer shares the connection with GIFs being loaded ahead for nearby posts, and when the site allows it, it downloads in several pieces at once.
- A large GIF you're viewing no longer gets dropped from the cache while nearby GIFs load ahead, so it doesn't download again.
- When Followed or Searches on the Saved page can't refresh, it says "Couldn't refresh" above the posts it still shows, instead of "Could not load some posts".

## [2.0.0] - 2026-11-25

### Added

- Scrolling down in Series, Library and For You's grid slides the header away so the grid gets the screen; any scroll up brings it back. At the end of a short list the header stays away, so the last row stays in view. Series keeps its search and Settings buttons, and the bottom bar stays.
- A saved search's Rename dialog has Edit search, which opens it in Search to change its tags, sources, filters or sort. Update saves the change under the same name and place, and its new-post count starts over. Closing Search's sheet without tapping Update leaves the saved search as it was.
- The menu in Search's sheet has Filter and sort, which opens the filters over the sheet without closing it.
- New posts in Followed and Searches have an accent dot and outline until you open them or come back later.
- A saved search saved with Popular, Top or Random shows that sort after its name, on its chip in Search and in its row.
- The search box also finds the series you follow, with their cover, manga or anime, and source. Picking one opens its page, also offline.
- When followed series need their extension, such as after restoring a Mihon backup, the Settings buttons in Series and Library and the Extensions row in Settings show how many. Extensions then starts its Manga and Anime sections with Missing extensions, which lists those series by the extension that provides them, to install or turn on. Those series can't be checked for new chapters until their extension is on.
- Missing extensions shows how far you read each series, such as "12 of 40 chapters · read Mar 3, 2026", and lists series no repo offers in a card per site their cover comes from.
- Switch source starts from the series' title in a search field you can edit, so a series another source titles differently (English or romaji, other punctuation) can still be found.
- Switch source searches only the sources you check under Sources, and remembers your choice for next time. Each extension's languages fold under it, and its box checks or unchecks them all. Sources you install later start checked.
- Pulling down on Series' Following grid shows what letting go does, "Check for new chapters" (episodes if you only follow anime, updates if you follow both), and the pill fills once you've pulled far enough. While the check runs, it shows how many series are checked out of how many, and stays in view as you scroll or switch tabs. When it finishes, it says how many series it refreshed, such as "Refreshed 12 series · 3 new chapters", then goes away. Series that couldn't be checked aren't counted, and if none could be, the pill just goes away and the failure card reports it.
- When Series couldn't check some series, its row now sits on a card. Tap it to see which series failed, grouped by extension and then by reason (Couldn't reach site, Timed out, Blocked, Rate limited, Source error), with Retry for each group. ✕ hides the row until a later check fails again. Each failed series offers Switch source in its menu. If a check fails while you are scrolled down, "N series couldn't be checked" appears with Show, which scrolls up to the card.
- Holding a series in Series' Following grid opens the same menu as its page's ⋮ button (Mark all as read or unread, Refresh, Switch source), plus Download for manga, which offers the page's Next 5 unread, All unread or All.
- For You has a Refresh button in its top bar that deals a fresh Mix.
- When no sources are enabled, For You offers Manage sources, which opens Settings › Sites.
- Restore backup also takes backups from Mihon, TachiyomiJ2K and Anikku. Their followed manga and anime appear in Series, with the chapters you read, the episodes you watched, where you stopped in each, and each manga's reading mode. Nothing you already have is removed, and importing the same backup twice adds nothing more. The extension repos the backup lists are added too, without contacting them. The preview names the extensions still missing, so you only need to install them, and a series opens once its extension is on here. The next background check for new chapters notifies you of chapters and episodes the backup didn't have yet, unless you already refreshed that series.
- Backups Theoria makes include your extension repos. Restoring one adds the repos you don't have yet, so a new device finds the repos your series came from; which extensions are on stays on each device.
- Restoring a Mihon, TachiyomiJ2K or Anikku backup no longer lists an extension you have as missing when it, or its language, is only turned off; the preview names what to turn on in Extensions. An extension never turned on here still shows as missing.
- Picture tags now cover videos and Pixiv animations in your Library too. Each is tagged from its preview first, then, while the phone charges and sits unused (usually overnight), a few frames from across the clip refine its tags, so a scene the preview doesn't show still counts. If the frames can't be read, the preview's tags stay.
- Trails: in the Viewer, a row under the top bar shows the post's creator, Similar, and its most characteristic tags. Tapping one opens that stream in place, and you keep swiping from there. The steps you followed are listed beside it: tap one to return to it, or go Back one step at a time to the post you started from.
- Tapping a tag in the Viewer's information sheet starts a trail too. Holding the tag opens the Search moves (include, exclude, save).
- Holding a tag step in a trail lets you remove just that step: the steps after it run again without it, and a Creator or Similar step ends the path there. Holding a step or a suggested tag also saves it to your saved tags.
- A "+" at the end of a trail's suggestions adds any tag as the next step, with that site's tag suggestions as you type.
- The Viewer's Save button shows the Codex the post most likely belongs in. Tap to save there, with Undo on the button for a few seconds. Hold it and slide onto another Codex, or New, to save there instead.
- Holding a post in any grid or shelf picks it up. Drop it on a Codex or New at the right edge to save it (with Undo), or on Like or Similar at the left. Letting go where you picked it up opens the post menu as before. Animated posts keep playing while you hold them, and in Search the Codices offered are the ones the Viewer's Save button would suggest.
- Swipe: a one-post-at-a-time way through a feed, opened from Swipe in the feed's filter sheet. Swipe right to like, left to skip, up to save to a suggested Codex, and down to hide one of the post's tags from For You. While you drag, the card says what letting go does. Undo reverses the last choice. The next card plays while you drag the top one away. If more posts fail to load, the deck offers Retry.
- The search box also finds your Codices, creators you follow or recently viewed, saved and recent searches, Settings pages, and a few switches you can flip right in the list.
- Codices found from the search box show their cover and how many posts they hold.
- Swiping the collapsed search bar sideways steps back and forward through earlier searches, each at the place you left it.
- When you open the app it checks followed creators and your most recently saved searches for new posts, at most every three hours. Library and its Saved section show a dot, and each row shows how many are new, until you open them. A saved search keeps its count until its results load, and posts its results leave out stay new.
- Galleries can be read left to right, right to left, or as one vertical scroll. Choose the mode at the top of a gallery's page overview; each gallery keeps its own choice, and the others follow Invert Scroll Direction. In vertical mode, swipe sideways to change post, pull down at the top to close, and the controls hide as you scroll down and return as you scroll up. The mode switch in the overview does the same as you scroll its pages. Vertical is offered for galleries of still images. Tall webtoon pages show sharp from the first page, the next six pages load ahead as you read, and with TalkBack the page in view offers Zoom and Media information.
- Search, creator profiles and For You show "No more results" at the bottom once a feed has no further pages, where the list used to just stop.
- A Codex's name is editable in place: tap it at the top of the Codex, type, and press Done.
- A Codex has a row of chips under its name. Filter by tag lists every tag in the Codex (type to narrow the list) and shows only posts that have all the tags you choose; the most common tags are one-tap shortcuts; the sort is a chip; Swipe opens the deck. Search sites, in the tag list, searches the sites with the chosen tags.
- With the Manual sort in Library, hold a Codex and drag it to move it, with Undo. Letting go without moving it opens its menu as before.
- Swipe on a Codex goes through its posts one at a time: swipe left to remove a post from the Codex, right to keep it. Undo reverses the last choice.
- Cleaning a Codex shows how many posts each comparison would remove before you confirm, and Review opens exactly those posts as a deck where left removes and right keeps.
- A Codex kept offline shows a ring on its tile and at the top of its page: how much is downloaded, and whether something failed. At the top of the Codex, tapping a full ring removes the offline copy (with Undo), tapping it during a download shows progress, and tapping an incomplete or failed one downloads the rest.
- While anything is downloading, a pill at the top of Library shows what's left. It opens one sheet listing offline Codices and downloads.
- Closing the app with Back no longer cancels your downloads: files already downloading finish, and the rest of the queue continues when you come back.
- Saving a post into a Codex kept offline downloads that post too.
- History: swipe a search or a watched post left to remove just that entry, with Undo in its place. Holding a search opens a menu with Save search and Remove from History; a post's hold menu has Remove from History too.
- History: the bookmark on a search saves it at once under its query, and Rename edits the name right in the row. A saved search shows a filled bookmark.
- Creator pages show the creator's most common tags as chips. Tapping one opens a trail for that tag.
- On a creator you follow, a divider marks where the posts you've already seen begin.
- For You is a deck: one post at a time, dealt in turn from your interests. Swipe right to like, left to skip, up to save to a suggested Codex, and down to hide one of the post's tags; Undo reverses the last choice. A label under the card names the interest that dealt it.
- For You: chips above the deck, Mix and one per interest, narrow the deck to that interest.
- For You: buttons under the card open more of one of its tags, its creator, or similar posts as a deck of their own. The steps you followed are listed at the top: tap one to return to it, or go Back one step at a time. A tag's deck has Save search.
- For You: liking or saving a card brings two similar posts a few cards later, labelled "Like one you liked" (or "More by" its creator where the site has no similar posts), and skipping several cards from one interest in a row deals that interest less often until you leave.
- For You: the grid button shows the same posts as a grid, and the deck button returns. The grid has no buttons under its posts: a post's tags, creator and similar posts open from the deck. The app remembers which one you used.
- For You: Hidden tags, in For You's Filters, lists the tags you've hidden and lets you unhide them.
- For You: with more than one profile, a chip at the top switches between them.
- The search box finds every setting: switches flip right in the list, and the rest open where they live.
- Followed creators: Check for new posts shows that it is running, and each creator has a Following button with Undo in the row.
- Series: a new tab for manga from Mihon extensions. Browse a source's popular series, search every source at once, and open a series to see its chapters.
- Extensions are third-party code, so each one stays off until you turn it on under Extensions, in the Series tab or in Settings. Turning one on shows the key it is signed with. The same page chooses an extension's languages and holds its settings.
- A source in the Series tab can show its latest series as well as its popular ones, where the source offers them. Filter searches just that source, with its own filters (genres, status, sort and so on); the chip shows how many you changed. Choices last until you pick another source or leave the tab.
- Chapters open in the Viewer, read left to right, right to left, or as one vertical scroll, with the mode kept per series. A chapter resumes at the page you left, is marked read when you finish it, and continues into the next one.
- Follow a series to keep it on the Series tab with its unread count. Followed series are checked for new chapters when you pull down on the tab and in the background (Settings, Check for new chapters), and a notification for a new chapter opens the series.
- Extension sources behind a browser check, such as Cloudflare's, get through on their own when the site allows it. When the site needs you to pass it yourself, the source says it needs browser verification, and Verify in browser opens the site over the screen you're on; once Theoria gets through, the page closes and the source loads again.
- When a source falls behind or breaks, Switch source in a series' ⋮ menu finds the same series on your other sources and moves it there. Follow and reading mode carry over. Each chapter keeps its read state and the page you stopped at, and one you left unread stays unread; chapters the old source didn't have count as read when they come before the one you were reading. The chapters already out are not announced as new. Open shows the other source's page first without moving anything.
- When an extension is on in several languages, the Series tab and series pages name the language next to the source.
- Profile backups include the series you follow, started, or marked chapters read in, with each chapter's read state and last page and the series' reading mode. Restoring only adds: nothing already on the device is undone. Which extensions are turned on is never in a backup, so a restored series says "Extension unavailable" until its extension is installed and turned on.
- Series chapters can be downloaded to read with no connection, even with the extension turned off. Tap the mark on a chapter to download it, cancel it while it downloads, or delete it once it's on the device. The Download menu above the chapters downloads the next 5 unread, all unread or all chapters, or deletes a series' downloads. Downloads continue in the background with a notification, also after a restart, and a chapter that can't be downloaded shows as not downloaded again.
- A followed series can download its new chapters by itself (Download new chapters, in the same menu), on Wi-Fi and other unmetered networks only.
- In Settings, below Check for new chapters: Delete after reading removes the downloaded chapters you've read when you close the reader.
- Downloaded chapters are listed under Offline in the Library's sheet, one row per series, and count toward offline storage. Removing a series' row deletes its chapters and cancels the ones waiting to download; Remove all offline copies does both for every series.
- The app now reads the list of installed apps to find extensions, and asks to send notifications when you follow a series.
- Series: anime from Aniyomi extensions, beside manga. Turn an anime extension on under Extensions, then browse, search and follow anime in the same Series tab; anime covers carry a play mark, and All, Manga and Anime chips narrow the tab once you have both.
- Extensions install from the same repos Mihon and Aniyomi use. Add a repo under Extensions, then Get extensions lists what it offers in your device's languages, or anything by name. Installing one turns it on. Theoria keeps its own copy, so it stays when you uninstall Mihon, Aniyomi or their forks.
- The Extensions page lists updates your repos offer, with Update all. Updating an extension another app installed gives Theoria its own copy and keeps it on or off as it was.
- An extension installed from a repo has Remove on its page.
- A repo that starts signing with a different key than the one it had when you added it offers nothing until you add it again.
- Episodes play in the Viewer. An episode resumes where you stopped, even past the point where it counts as watched (85%), and starts over only if you left it in its last two minutes. It goes on to the next one when it ends.
- While an episode plays, the stream button lists every server and quality the source found, with subtitles and audio beside it and next episode on the right. Double-tap a side of the picture to skip 10 seconds.
- Subtitles come on by themselves, in your phone's language when the episode has it. Off stays off for the episodes that follow.
- When a stream doesn't start, the next one is tried for you; when one stops partway because its link expired, a fresh link is fetched and playback picks up where it was. Retry fetches fresh links too.
- New episodes of an anime you follow are checked and notified like new chapters.
- A notification for one new chapter or episode has a Read or Watch button that opens it in the Viewer; tapping the notification still opens the series.
- Switch source works for anime too, between anime sources, and keeps the episodes you've watched and where you stopped in each. An episode the old source didn't have stays unwatched.
- Extensions that stream by torrent are listed but can't be turned on, and an anime its source splits into seasons says seasons aren't supported yet. Episodes can't be downloaded yet.
- Following has Sort & filter: show All, Unread, Not started, In progress, Caught up or Completed series, and sort by Most unread, Last updated, Recently read, Recently added or Title. Your choice is kept, a dot on the button shows while a filter hides series, and No matches offers Show all.
- Statistics count time spent reading series and watching anime as their own categories, Reading and Anime, also in shared stats and comparisons.
- Sites: every built-in site has a Re-test button, as added sites do. A built-in site's page shows its address with Working and Re-test, so a site that needs no account no longer opens to a blank page.
- Extensions: with nothing installed and no repo yet, the page offers Add repo. Once you have a repo, Repos leads on to Get extensions.
- Get extensions can show other languages: pick one, or All languages, from the language chip. A search looks through the languages chosen there (your device's, by default), and offers matches in other languages when it finds none. With both manga and anime on offer, All, Manga and Anime narrow the list to one kind.

### Changed

- Series' Following grid shows each series' unread chapters (or unwatched episodes) as a bold count on the cover's top-left corner, instead of the small red badge. A Downloaded filter in Sort & filter shows the series with chapters on the device, and while it's on, each count also shows how many are downloaded.
- The current sort is shown by name with an arrow: above Series' Following grid (tap it to reverse the order), on a Codex's sort chip, and in place of the Codices sort icon. In every sort list, tapping the selected sort again reverses it. Opposite pairs such as Name (A–Z) and Name (Z–A), or Most and Fewest posts, are now one choice each, and Watch time, Opens and Creator can be reversed too. Following remembers the direction.
- Series' top-right button opens Settings again, where the Settings tab used to be. Extensions is now the first row of Settings. When followed series need their extension or extensions have updates, the button and the row show how many, and the row lists each kind on its own line.
- Importing a Codex moved from its own button in Library into Create Codex: tap +, then Import.
- The Viewer's accent colour now shifts from one post's colour to the next as you swipe, following your finger, instead of changing after the swipe ends. When the next post's colour isn't ready yet, it fades in once it is.
- The Viewer no longer rotates on its own. How you hold the phone decides, following the system's auto-rotate setting. The rotate button is always there while the rotation isn't locked, so you can turn the Viewer without system auto-rotate; it stands out when a post would fit better the other way.
- The Viewer has a rotation lock that keeps the current orientation until you unlock it, and it stays on between Viewer visits. The Auto-Rotate Videos setting is gone.
- In landscape, the Viewer's rotate, lock and slideshow buttons sit in the thumbnail strip's row instead of floating over the picture.
- In Play Next and slideshows, every post stays on screen for at least five seconds. A shorter clip, GIF or Pixiv animation replays until then and moves on at the end of a play-through, and touching, zooming, seeking or showing the controls starts the five seconds again.
- Swiping back to an earlier post in Play Next or a slideshow stops it moving on by itself until you go forward again. A small pause badge on the playback settings and slideshow buttons shows while it's stopped.
- Settings has a Series group, after Sources, holding Extensions, Check for new chapters and Delete after reading. Sources now holds only what applies to every source.
- Swiping through posts stays fast after long use.
- Scrolling Search, For You and Codex grids is smoother: loading more results, liking a post or ticking a post in a Codex's edit mode no longer redraws every card on screen.
- In the Viewer, the controls disappear at once when you tap to hide them, instead of fading out. Showing them still fades in.
- Tapping to show the Viewer's controls responds sooner.
- Turning gallery pages quickly stays smooth: the page you're on is saved within a couple of seconds, and when you leave the Viewer or the app, instead of on every page turn. Reopening a gallery still lands on the page you left.
- For You no longer deals cards you skipped in the last 30 days, even after the app restarts. Start over at the end of the Mix brings them back.
- For You opens on the cards that were next when you left, instead of a blank deck while it loads. New cards follow behind them, so nothing moves under your finger; Refresh deals a fresh Mix.
- The app opens sooner when you have many downloaded chapters or offline copies: "Preparing your library…" no longer waits while every download is checked. For a moment after opening, the Offline sheet shows its progress bar until that check finishes.
- Opening a post in the Viewer loads its first page before looking up the posts next to it, so the first page appears sooner on a slow connection.
- For You learns from every tag of the posts you like, not only the first 20 in the site's order. On Gelbooru and Danbooru, whose tags come alphabetically, interests further down the alphabet now shape your Mix too, including for posts you liked before this update. A post you both liked and saved counts once.
- For You plans a Mix faster when you have liked many posts.
- Still images in the Viewer fill the screen's width in portrait, without the gap at the top or the border around each image: manga chapters, galleries and single pictures alike. Videos and animations keep their place below the top bar.
- Viewer subtitles now render as outlined white text with no dark box behind them (unless Android's system caption style is turned on) and sit closer to the bottom of the picture when controls are hidden, moving clear of the timeline when controls appear.
- Episode playback in the Viewer now shows the series and episode on two lines at the top left, puts Subtitles, Audio, Servers and More (with Start over) at the top right, centers Previous, Play/Pause and Next over the picture, and places Lock, Rotate, Speed, Picture-in-picture and landscape Fit/Fill cleanly above the timeline. Server, subtitle, audio and speed pickers now open as spacious bottom sheets.
- Locking an episode hides controls and blocks accidental taps, swipes, pinches and Back; tapping or pressing Back reveals only the lock icon to unlock, and lock stays active across automatic moves to the next episode.
- Video timelines across the Viewer now tint the buffered range ahead of the current playback position.
- Pulling down on the Series tab notifies you of the new chapters and episodes it finds, the same way the background check does.
- The background check for new chapters checks quiet series less often. A series that releases often is still checked every time; one with nothing new for months is checked every two days. The check also waits while the battery is low. Pulling down on Following still checks every series.
- Downloading chapters, checking followed series for new chapters, a series' images and a chapter reopened from where you left off start only the extension that series comes from, not every extension that is on, so they no longer wait for the others to load.
- In the reader's chapter strip, downloaded chapters and chapters the reader has loaded show their first page instead of the series cover, so chapters are easier to tell apart.
- When a series' chapters open on the same page, such as a scanlation group's credits, the reader's chapter strip shows each chapter's second page instead, and remembers that for the series.
- Chapter pictures in the reader's strip show the top of the page, below its blank margin, so a long webtoon page no longer shows a slice from its middle.
- When a series chapter's pages fail to load, the Diagnostics failure log records why, including whether the site refused the request outright.
- The Diagnostics failure log names the extension source behind a failed image, and records when an extension image was sent without its source's own connection.
- The Diagnostics failure log records why an extension failed to load, and when one needed something Theoria doesn't provide.
- A tag trail now narrows the search you were in, adding the tag to it, instead of searching that tag alone.
- In the Viewer's information sheet, tags the current search already covers show as included or excluded.
- Animated only now asks each site for animated posts instead of filtering a mixed page on the phone, so animated results fill the feed from the first page, on Pixiv especially. Turning it on or off re-runs the search like changing the sort, and saved and recent searches remember it. If you had it on, tap it once more after updating.
- The composer's built-in "Animated" saved tag group is gone: Animated only now does that job everywhere.
- A tag trail keeps the filters of the level it starts from: Animated only, the date range, the sort, excluded tags, and hiding liked, saved or watched posts.
- Trail chips lead with tags that are clearly more common in what you like and save than in what you watch, such as the characters, series and artists you follow, plus your saved tags, saved searches and repeated searches, then add tags too rare to judge yet. Tags that are on everything alike, such as "image", "blush" or "censored", tags on nearly every post in the current stream, and tags for text on the image, such as "artist name", "watermark" or "twitter username", are left out.
- Swipe no longer offers to hide tags that are on nearly everything you watch.
- The Save button and the Save to Codex list suggest the right Codex more often. A tag that is rare in your library counts for more than one that is on half of it, and a Codex you just saved into moves up for the next half hour or so.
- The app has three tabs: Search, For You and Library. Library holds Codices, Saved (Likes, Followed, Searches) and History, which was Recents. Settings opens from the gear at the top of Library.
- The Viewer's actions (Like, Info, playback settings, page overview, More) moved from the top bar to a dock at the bottom of the screen.
- Search runs as you edit it: adding, removing or excluding a tag, or changing the source, sort or dates, updates the results after a short pause. The Search button is gone: the keyboard's Done key adds the tag you typed, and pressing it on an empty field closes the editor.
- The search editor is a sheet over the results instead of a full screen, so you can watch the results change.
- A search is added to History once you close the editor on it, scroll its results, or open a post, so half-built searches no longer appear there.
- Post menus in For You and on creator pages now show tag counts, and holding a tag saves it, as they already did in Search, the Codex and the Viewer.
- A Codex collection's "Resolving durations…" line now spans the full width, as in other feeds.
- In a post's hold menu, the creator's name at the top now opens their profile, as in the Viewer's information sheet, replacing the separate creator button.
- Removing no longer asks first where it can be undone. Removing posts from a Codex, deleting a Codex, and removing a custom site, a download or an offline copy happen at once, with Undo where the item was. Nothing is actually deleted until Undo is gone: a deleted Codex comes back until you leave Library, and files stay until the sheet or screen is left or the Undo runs out.
- Follow on a creator page is a labelled button, and unfollowing shows Undo in its place.
- Hiding a tag in For You now hides every interest that includes it, and every post that carries it, not only interests with exactly the same tags. Hidden tags lists them.
- For You shelves you pinned, and For You searches you saved, are now ordinary saved searches that open in Search: one per site the shelf searched, named for the site when there are several.
- Swiping sideways on For You's deck no longer switches tabs, so it cannot fight a card swipe: change tabs there from the bottom bar. The other tabs, and For You's grid, swipe between tabs as before.
- Downloads started from For You are labelled "For You" instead of "FYP".
- Opening For You no longer adds an entry to History, and earlier For You entries are gone from it.
- Settings keeps what you set once. Hidden tags moved to For You, Source mix to Search's source picker (with Unified chosen), and default video quality to the Viewer: the quality you pick in a video's playback settings is used for other videos too. Offline Codices and downloads are managed from Library.
- Custom site edits apply as you make them, without a Save button. Keys still have Save.
- Backup has its own page in Settings. Back up profiles opens the file picker directly, with a switch for including History and statistics.
- The app says "posts" where it sometimes said "items", and "Codices" where backups said "collections". Empty lists show a short label instead of a sentence.
- Every site that wants a browser check, built-in, added in Sites or from an extension, now asks the same way: Verify in browser opens the site over the screen you're on instead of sending you to Settings, and closes by itself once Theoria gets through, so the screen you were on loads again. If the site lets the browser in but still refuses Theoria, the page says so. A built-in site you've verified once renews its check out of sight when it expires, as added sites and extensions do.
- Series cards now show their title inside the bottom of the cover over a scrim, mark already-followed series with a Following badge in browse and search, and the Series search bar matches the Search tab's collapsing pill bar.
- In global Series search, each source header opens that source's dedicated search when tapped, and shows its language underneath when your sources' languages differ.
- The Series tab has two views, Following and Browse, switched at the top. It opens on Following once you follow something, and on Browse until then.
- Browse shows one source at a time: tap its name to pick another source, grouped into Manga and Anime, then choose Popular or Latest and Filter beside it. A source without Latest shows only Filter. The same controls sit above a source's own search.
- The search bar narrows Following by title as you type; on Browse it searches every source. When nothing you follow matches, Search all sources takes the title to Browse.
- Series pages now open with a blurred cover backdrop, a Follow button beside Open in browser and Share, tap-to-zoom cover preview, long-press title copy, an expandable About section with genre tags that open that source's genre filter, a full-width Continue reading button, pull-to-refresh, card-styled chapters showing scanlator groups, and a floating top bar that hides as you scroll down and returns as you scroll up.
- On a series page, the top bar now searches chapters inline, holding a chapter offers per-chapter read/unread, Mark previous as read, and download actions, bulk read/unread changes offer Undo, and the chapter list's filter button remembers sort and filter choices per series with quick-clear pills under the header.
- Back up profiles opens a sheet holding Include History and statistics and the Back up button. The Backup page itself shows Back up profiles and Restore backup, and notes that Restore also takes Mihon and Aniyomi backups. Daily backup has a group of its own below them.
- A looping clip in the Viewer lets the screen sleep after 10 minutes without a touch once it has started over, like reading a chapter. Episodes and videos that play once still keep it on while they play.
- Statistics stop growing with every tag you see: each site keeps counts for its most-watched tags. A niche tag kept on only two or three posts may stop counting as an interest, so Trails offer it less. A backup with statistics made once a site reaches that limit needs this version or newer to restore.

### Removed

- For You's shelves, with See all, pins and dismissals, and its video length filter. The deck and its grid replace them.
- The "For You searches" count in Statistics.

### Fixed

- The Sort & filter title no longer moves when Reset appears.
- In For You's deck, dragging a post up far enough to save it now highlights the Codex it will go to, instead of saving to one you couldn't see. Sliding onto another Codex moves the highlight there. Dragging down far enough highlights the tag it will hide the same way.
- With Next in queue paused or held, a video that repeats starts over at once. It no longer shows a loading spinner for a second at every loop.
- Zooming into a video or animation in the Viewer keeps its thin progress bar at the bottom edge of what you see, instead of leaving it across the middle of the zoomed picture.
- Dragging a For You card diagonally shows the side hint (Skip or Like) and the Codex or hide targets together, instead of flickering between them. The one letting go would pick is highlighted, and the other dims. The Codex your finger is on fills with the same accent as Like and Skip.
- Leaving a chapter or an episode closes the reader or player all at once. The dark background no longer disappears first while the pages or video stay on screen a moment longer.
- Swiping back from a series page, Settings, Extensions or another full screen slides it away, as the back arrow does. It no longer fades with its text drawn over the screen behind it.
- Closing a gallery you read in vertical mode fades its pages out along with the dark background. They no longer stay on screen after the background is gone.
- A trail step that would hold only the post you're on, which happens quickly on Hitomi where each post is a whole gallery, now says "No other posts" instead of opening a step with nothing new.
- A trail step whose site couldn't be reached now says "Couldn't load" instead of claiming there were no posts, and a creator page's tag chip stays usable after a failed load.
- A gallery that is the only post in the Viewer's thumbnail strip spreads its pages across the whole strip instead of leaving empty space beside them.
- Missing extensions no longer says "Language off" for every installed extension that is on. It names the language that is off and turns it on, says when the extension couldn't load, or says the installed version doesn't offer that series' source.
- Unlocking the Viewer's rotation keeps the orientation you chose with rotate before locking, instead of snapping back to portrait when system auto-rotate is off.
- The Viewer's thumbnail strip stops at its first and last posts. It no longer leaves blank space beside them or lets you drag past either end.
- Holding and dragging to seek a video while the controls are hidden no longer flashes the controls at the start of the drag.
- In galleries tagged animated, the Viewer no longer leaves an empty band above the bottom bar on pages that are still images, and shows their page scrubber again.
- Once a post is saved, the Viewer's Save button names the Codex it is in, with a check, instead of showing the next suggestion with a check as if the post were already there. Tapping still saves to the next suggested Codex, shown beside it as its cover with a plus.
- A chapter you come back to, including after swiping the app away, opens where you were on the page in vertical reading, not at the top of that page. Chapters you left before this update still open at the top of their page.
- Asura Scans pages no longer risk showing scrambled when they load again after the app has dropped them from memory.
- Reopening a chapter no longer waits behind the pages of the chapter you just closed, so its pages show sooner on sites that limit how fast they can be loaded, such as Asura Scans.
- Opening a chapter loads its own pages before the chapters around it, so on sites that limit how fast they can be loaded, such as Asura Scans, its first page shows sooner.
- A spinner shows over a chapter until its pages arrive.
- Swiping up while a chapter still shows only its cover no longer jumps to the next chapter.
- A Pixiv animation whose details came back garbled once gets its length again on the next try. It used to stay without one until the app restarted.
- Going to Recents and back no longer repeats the check for new posts from followed creators and saved searches each time; each one is checked at most every three hours, even when you leave the app before the check finishes.
- Reopening the app after Android closed it in the background no longer downloads trending tags again; they refresh at most every 12 hours.
- When a site answers "too many requests", searches, trending tags, new-post checks and background picture work stop asking it for at least 10 minutes instead of retrying, so a short limit is less likely to turn into a block for hours. Searches on that site say "Too many requests. Try again later." until then, and testing it in Settings › Sites says the same without sending anything.
- Library pictures whose preview fails to load are tried again after a day, not every time the phone charges, and pictures are not fetched from a site that is limiting requests.
- Statistics keep the time from your last visit when you leave the app with Back. The daily automatic backup also includes that time.
- The screen can turn off again while a video in the Viewer is paused or finished, and while you browse feeds with playing cards. Playing videos, including in picture-in-picture, still keep it on.
- The notification saying chapters wait for their extension no longer stays up after chapter downloads fail. It comes back once downloads get through if those chapters are still waiting.
- Searches shows each saved search's newest posts first, matching the new-posts count, even when the search was saved with Top, Popular or Random. It used to show the same top-scored page every time. Opening the saved search in Search still uses its own sort.
- Scrolling Followed or Searches, sorted by Recently added or Oldest first, adds posts below the ones already shown instead of slotting them in throughout the grid.
- Gelbooru, rule34.xxx and other Gelbooru-style sites date posts by when they were uploaded, not when their tags were last edited, so newest-first orders and date filters match the site.
- When refreshing Followed or Searches fails, the posts you had stay and the error shows with Retry, instead of failing silently.
- A series you followed before its source listed any chapters now notifies you when its first ones come out, when the source dates its chapters. Before, those first chapters arrived silently.
- Pressing Back twice quickly to leave the Viewer now goes back two screens. The second Back used to be lost while the post slid back into its card.
- Download new chapters also gets the chapters a series page finds when you open or refresh it. Before, opening the page counted them as seen, so they never downloaded.
- A turned-off or removed extension no longer holds up other chapter downloads: chapters from other sources keep downloading, and a notification says how many chapters wait for their extension.
- A series notification opens its series even when the app was last opened from a notification for the same series. It used to only bring the app forward.
- When chapter downloads fail within one series, the notification opens that series, and names the chapter when only one failed.
- Pulling down on Following says when followed series couldn't be checked, with Retry, instead of looking the same as finding nothing new.
- The Series tab no longer loads a source's listing while it shows Following or a search.
- A series page's chapter list stays smoother while chapters download.
- In the Viewer's page overview, the Back arrow at the top closes the overview instead of the whole Viewer, the trail row no longer covers the reading-mode switch, and the last pages are no longer hidden behind the buttons at the bottom.
- The screen no longer turns off while you read a manga chapter. After 10 minutes without a touch or page turn it sleeps as usual; slideshows still keep it on.
- Start over in a manga chapter's information sheet closes the sheet, as it does for episodes.
- For You cards a Save brought in say "Like one you saved" instead of "Like one you liked".
- Settings › Picture tags no longer counts a video or animation as tagged while its frames are still to be read.
- Going back to a For You trail in the grid returns to where you were in it, instead of its top.
- Series from extensions that need extra details to find a series or chapter again now open after you restart the app or import a Mihon or TachiyomiJ2K backup, instead of failing to load their chapters or pages.
- Tapping the Series tab again while on it no longer collapses its search bar.
- Opening a chapter of a series from sites like Asura no longer shows an HTTP 403 error while its pages load: the series cover shown meanwhile is fetched the way the site requires. The cover now also shows for the first chapter you open after starting the app, and for downloaded chapters.
- Opening an extension series chapter no longer fails some of its pages with "Network request failed unexpectedly" while the app checks for extension updates.
- In vertical reading, a long page that is still loading no longer looks like a blank black screen until you scroll to its middle: its spinner, or its Retry if it failed, stays in the part of the page you can see.
- Tapping a tab while the app was still sliding past it to another tab did nothing. It now goes to the tab you tapped.
- Undoing a save to a Codex you just created with New also removes that Codex, instead of leaving it behind empty.
- History was blank while it loaded. It now shows that it is loading.
- The offline storage error told you to reopen storage. It now has a Retry button.
- A Codex's tag list could show a post's raw ID. It no longer does.
- A backup preview said "1 profiles". Counts now use the right singular and plural.
- Using the Back gesture from the edge of the full-screen Viewer often swiped to the next post on the way out, marking a post you never saw as watched. The Back gesture no longer changes posts.
- Tapping Retry on a Hitomi page while its gallery was still loading could shrink the gallery back to its cover when the retry finished. The full gallery now stays.
- Pixiv animations in the Viewer started over from the first frame when you swiped away and back. They now continue where they left off, as GIFs do.
- In a Hitomi gallery saved for offline, the Viewer's page overview loaded each page from the site instead of the saved copy, so its tiles stayed blank offline. They now show the saved pages.
- A creator page that failed to load while you were offline didn't say so, and stayed on its error after the connection came back. It now says you're offline and retries by itself, as Search and For You do.
- Past about 1,000 posts Gelbooru refuses to return more results, which Search reported as "Gelbooru returned malformed JSON". It now says "Gelbooru won't load results past this point".
- Coming back to Search while its results were still loading could leave the list at the top, or slightly above where you left it, instead of at your saved place. Search now returns to the exact place once the posts it needs have loaded.
- If the system closed the app in the background and you switched away and back while Search was reloading, your saved place in the results was lost. It is now kept.
- Resetting a search, tapping the Search tab again, or opening a post from a related shelf while Search was still returning to your saved place could be undone a moment later, when the list jumped back to the old place. The list now stays where you sent it.
- Coming back from a post to Search with the search bar open made the results slide down for a moment. They now appear in place.
- A creator's bio that you had expanded collapsed again after you opened one of their posts and came back. It now stays expanded.
- When Cloudflare challenged Iwara or nhentai, every request failed as if the site were down. They now switch to the site's mirror, as they do during other outages.
- Leaving a Hitomi search while another search was loading the same index could make the other search fail. It now finishes loading.
- A Hitomi gallery too large to read made the whole search fail with an internal error. Search now leaves that gallery out, as it does with galleries that fail to load.
- A Danbooru page with a post dated beyond the range the app can read failed to load entirely. That post now shows without a date.
- Restoring a profile backup with more Recents than the limit left the trimmed posts' data behind in storage. It's now deleted.
- The Saved searches collection left work running in the background each time its list redrew, which added up over a long session. It no longer does.
- When a restored Unified search had source-only terms removed, the notice saying so disappeared. It now stays.
- Multi-Search's notice that it removed source-only terms never appeared when you turned on a source that needed it. It now shows.
- Diagnostics now records a single-source search whose first page failed, as it already did for later pages and retries.
- A Unified search that failed for a reason outside any one source showed "Pixiv returned a temporary unknown error", even with Pixiv off. It now shows the actual error.
- Tag counts in Search's post menu could show another source's count for a tag with the same name. They now come from the post's own source, as on other screens.
- With Hide liked or Hide saved on together with Hide watched, Search's empty state named only liked or saved posts. It now names every kind it hid.
- After changing video quality, tapping Retry or coming back to a video, the Viewer could repeat your last double-tap seek. Each double-tap now seeks once.
- Pixiv animations held back the Viewer's comments and the preloading of nearby posts for about a second and a half, because they never reported that they had loaded. They now report it as soon as their first frames are ready, including when you swipe to one that loaded in advance.
- When a post kept failing to load, the Viewer kept retrying it without end. It now tries once, and again when you come back to the post or tap Retry.
- Back did nothing while Retry was waiting for the site to answer. It now closes the Viewer right away.
- When related posts were added to the Viewer, playback speed went back to 1x and a paused video started playing. Both now stay as you set them.
- The Viewer's media overview closed when the feed loaded more posts in the background. It now stays open.
- With a related shelf open and a filter on, creator pages loaded their next page before you reached the end.
- In the Followed and Saved searches collections, an open related shelf made the next page load slightly early.
- Cards in Codex collections and Recents waited for their own images as you scrolled. On unmetered networks they now load ahead, as in other feeds.
- Undo search, and reopening the app, could leave Search at the top when your saved place was far down the results, because loading stopped after three pages. Search now keeps loading until it reaches the saved place.
- An extension repo with an oversized index, broken or hostile, can no longer exhaust the app's memory; Repos shows it as "Too large" instead.

## [1.9.2] - 2026-11-18

### Fixed

- The post counts next to a saved nhentai gallery's tags could disappear after the gallery was opened while nhentai was only reachable through its backup copy, or after importing a shared collection that contained it. Saved counts now stay until nhentai reports new ones.
- If Settings, Statistics, your custom sites or the last-screen state became unreadable a second time, the copy of your original data kept from the first time was replaced by the newer, nearly empty file. Each unreadable file is now kept separately.
- If an unreadable Settings, Statistics, custom sites or last-screen file could not be set aside, it was overwritten anyway and its data was lost. The file is now left untouched, and the app shows "Saved data could not be opened safely." until it can be set aside; Retry tries again.
- After going back to an older version, Settings, Statistics, custom sites or last-screen data saved by the newer version could close the app at launch. It now shows "Saved data could not be opened safely." and leaves that data untouched.
- When Settings, Statistics, custom sites or the last-screen state had to start over because their file was unreadable, Settings → Recovered storage now lists it, as it already did for other saved data. A kept copy that has since changed is left off the list.
- Removing a collection's offline copies in Storage now also deletes the ones that could no longer be opened, such as copies saved by builds before 1.4.0, and a collection with only such copies is listed there with 0 posts available. Before, only Clear removed them.

## [1.9.1] - 2026-11-18

### Changed

- When the next page of a feed fails to load, its error card now has Dismiss next to Retry, so you can keep browsing the posts already loaded without the card taking up the top of the screen. This covers Search, account pages, and Saved searches and Followed in the Codex, plus Search's "Source account required" notice. A new, different error shows again; errors with no posts to browse still offer only Retry. Account pages now also support pull to refresh, which resumes loading after a dismissed error.

### Fixed

- Vertical and square videos fill the picture-in-picture window instead of showing black bars on the sides and top.

## [1.9.0] - 2026-11-17

### Added

- While you type a tag in Search, tags you've searched before appear first, marked with a history icon, up to three at a time. That includes artists, groups, parodies, characters, languages and Hitomi's female and male tags: each shows where you type that kind of tag, or after a prefix like `artist:`, and is added with its type. Searches still in Recents count from the start.
- Posts with more than 16 tags get a Filter tags field above their tags in the Viewer's info sheet and in Search. It matches tag names and translations and shows every match, including tags hidden behind "+N more". In landscape, the Viewer keeps the field behind a search button in the Tags header.

### Changed

- With Instant Seek on, the video follows your finger while you drag its timeline instead of freezing until you stop. It pauses and goes silent during the drag, then plays from exactly where you let go.

## [1.8.0] - 2026-11-17

### Added

- Inside a Codex, including Likes, Saved searches and Followed, posts can sort by Longest, Shortest, Most watched, Most opened, Most pages, Fewest pages and Creator (A–Z). Longest and Shortest appear only in Codices with videos or animations. They look up any unknown lengths, and posts move into place as the lengths arrive.

### Changed

- Newest and Oldest inside a Codex are now called Recently added and Oldest first, matching the Library.
- Account pages in landscape fit the avatar, name, stats, Uploads/Favorites switch and Follow into one bar, so the grid gets most of the screen. The bio sits behind the info button.
- Closing a post keeps the feed where you left it. If the post's card is off screen, for example after swiping to another post, the feed scrolls only far enough to show it instead of centring it.
- Search's bar stays tucked away after you close a post instead of expanding and pushing the results down.
- Search results, feed filters and sorting are worked out in the background, so scrolling doesn't stutter while a page arrives.
- GIFs, large images and Ugoira animations in the Viewer draw with less stutter.

### Fixed

- A video you paused in the Viewer stays paused, at the speed you picked, while the feed behind it loads more posts. Before, each newly loaded page started it playing again at normal speed.
- With a video length filter on, the related posts shelf comes back from the Viewer with its posts showing. Before, posts whose length had been looked up disappeared from it for a moment.
- After Android reloads the app, Search returns to where you were even when that is below the posts loaded so far.
- In a Codex's edit mode, tapping a post's checkmark selects it, and Back ends selection before it leaves the Codex.
- The stats card in Settings has a title like the other groups.

## [1.7.0] - 2026-11-15

### Added

- Booru posts have "Open original post" in the Viewer's More menu, which goes to the page the booru says the file came from, usually the artist's own Pixiv or X post. It opens in the Viewer when that site is one of your sources, and in the browser otherwise.
- Booru posts have "Find on other sites" in the Viewer's More menu. It looks the file up on your other Danbooru, AIBooru, Gelbooru, Rule34.xxx and custom booru sites and opens what it finds in the Viewer, one post per site, or says "Not on your other sites".
- App lock, in Settings under Storage & app. With it on, the app asks for your fingerprint, face or screen lock when you open it and again when you come back after more than a minute away, and Android no longer shows its screen in the recent-apps view.
- A slideshow button in the Viewer, on the lower right of still images. It shows each image for five seconds with a thin line for the time left, plays videos and animations through once, and moves through the queue until it ends or you touch the screen.
- Save to Codex turns green with a checked bookmark when the post is already in one of your Codices, both in the Viewer's Info and in the long-press menu on feeds. Likes doesn't count.

### Changed

- Swiping to the next or previous post in the Viewer shows its comment count right away, since the neighbouring posts' counts load ahead of time.
- Swiping between videos or animations with the controls showing keeps a timeline on screen the whole way: the next post's timeline slides in with it, at 0:00 until its media loads, instead of appearing only after the swipe settles.
- With the controls hidden, the thin progress line under a video or animation runs along the bottom of the media itself, as wide as it, instead of the bottom of the screen.
- A file that several sites host now shows once when you search them together, instead of one card per site. This covers Danbooru, AIBooru, Gelbooru, Rule34.xxx and custom booru sites, in Search, For You and live Codices.
- A post you liked, saved or watched on one booru site is recognised when another site shows the same file: its heart is filled, "Hide liked", "Hide saved" and "Hide watched" hide it, and For You stops suggesting it. Unliking that copy removes the like from every site where you liked the file. Your Library still lists only the posts you saved.
- Save to Codex no longer offers Saved or Likes. Liking a post is how it gets into Likes.
- Save to Codex uses the width in landscape: search, profile and Create Codex move to a left column, and Codices show in two columns beside them, so many more fit on screen.
- Save to Codex lists the Codices that already hold the post first, in either sort order.
- The long-press menu on feeds and the Viewer's Info now offer the same actions. Feeds gain Like, Share, "Open original post", "Find on other sites" and "Open in browser"; the Viewer's More menu gains "More like this", "Start over", "Copy tags", "Copy link", and "Remove from Codex" when opened from a Codex.
- Removing a single post from a Codex now says "1 post removed" instead of "1 posts removed".
- Share opens Android's share sheet with the post's link, in the Viewer and on feeds, instead of copying the link.

### Fixed

- Restoring a backup with "Also apply global preferences" ticked now brings back the Codex Library's sort order and the old search bar choice, which it used to leave as they were.
- When a search fails because a site wants a browser check, its error and its source chip offer "Verify in browser", which opens that check, instead of a Retry that would fail again.
- Holding a video or animation at 2x no longer changes brightness or volume when your finger slides up or down; a sideways slide still scrubs.
- Sliding your finger after a long press on a still image opened Post Info no longer drags the Viewer behind the sheet.
- The Viewer's rotate button no longer jumps when the controls hide or come back; it glides with the bottom bar and settles in the corner.

## [1.6.1] - 2026-11-12

### Changed

- The Viewer's rotate button is always available with the controls, so you can turn the screen by hand on any post.
- The Viewer's post strip fills the width with more thumbnails in landscape instead of seven widely spaced ones.
- The search tray under a post's tags, and in Codex tag search, folds to one line beside Search. It starts folded in landscape; tap it to edit the search.

### Fixed

- The Viewer's rotate button no longer floats high above a landscape video's timeline or a multi-page post's page bar.

## [1.6.0] - 2026-11-12

### Added

- A comment button in the Viewer opens a post's comments in the info sheet, for Pixiv, nhentai, Danbooru-family and Gelbooru-family sites.
- Holding a comment opens its actions.
- Tapping a comment's author opens their account page.
- Account pages for Gelbooru-family sites, Danbooru, Pixiv and Iwara show the profile details and the account's feeds on tabs.
- The Viewer rotates to fit a video when it opens. A rotate button flashes on new posts.
- Brightness control now works for all media, and holding the screen scrubs a video's timeline.

### Changed

- Navigation is more responsive in landscape.
- Gelbooru-family accounts load favorites with one search per page, so they load faster.
- Typing an nhentai ID on Search opens that post right away, before it is added as a tag.
- Custom booru sites now show a post's smaller sample image first and then the original, like the built-in boorus.
- Gallery pages show their thumbnail while the full page loads, for every source.
- The Viewer now prepares the previous post as well as the next one, so swiping back starts sooner.
- Pixiv animations next to the one you are viewing now download ahead of time when you are not on mobile data.
- Brief network errors and server hiccups are retried automatically, on Custom Sites too.
- Opening a post while its card is still loading details reuses that request instead of sending a second one.
- Cards no longer download a duplicate copy of an nhentai or Hitomi image as if it were a sharper version.

### Fixed

- Swiping back to a finished video now restarts it from the beginning, instead of ending it again and skipping past it.
- Opening a creator page keeps the Viewer open beneath it, and a creator-feed Viewer closes when you open another creator.
- Quick swipes in the Viewer no longer bounce back on the first try after landing on a new post.
- Open in browser now opens your browser instead of reopening the post in the app.
- Hitomi video cards now autoplay in search results.
- Iwara video cards now autoplay once their details load, in search, For You and creator pages.
- A post whose site answers with a different post now shows an error, instead of loading forever.

## [1.5.0] - 2026-11-10

### Changed

- When a link leads you to set up a site, that post now opens once the site is added, instead of the link being forgotten.
- The message for rejected API keys now mentions keys limited by IP address or permissions.

### Fixed

- The update prompt now shows the new version, its download size and its release date, instead of the word "unknown".
- A site's API key is now tried first when you add, re-test or browser-check it, so a valid key works even where visitors without an account are refused.
- A wrong API key is reported when you enter it, instead of being saved without being tested.
- Saving a new API key lets the site's requests through again right away, instead of waiting out a "site is down" mark.
- Adding a site back after removing it no longer leaves it marked as down for up to 10 minutes.
- A site with a saved key is no longer marked as needing verification by the check that runs at launch.
- A shared post whose files a site withholds from your account now says so, instead of "post was not found".
- Error text now points to Settings > Sites, instead of an Accounts page that no longer exists.

### Added

- Share or download your Codex stats as a file across any of your profiles, leaving out any profile, Codex or post first, and the totals are recalculated to match.
- Compare your Codex stats with a file a friend sent you, including top posts you can open in the Viewer.
- Shared stats now include your overall time in the app, app opens, posts watched and saved, and searches, which you can leave out, and the comparison shows them side by side.
- Top posts in a stats comparison now show thumbnails.
- Settings has a Diagnostics report that shares or downloads recent crashes and errors as a file, with web addresses and account details removed.
- Posts in a Codex's Top posts list in Stats now open in the Viewer when you tap them.
- When a site refuses your account in search, a re-test or a shared link, a button takes you straight to that site's API key field.
- A site that needed a browser check shows its API key fields before you add it.
- Images and videos that a Danbooru-type site refuses are retried once with your API key, on that site's own addresses only.

## [1.4.0] - 2026-11-09

### Added

- In the Viewer, drag the page bar of a multi-page post to move page by page, with a floating preview of the target page and its neighbours.
- Multi-page posts show stacked cards in the Viewer's post strip, so you can spot them before opening them.
- The open post unfolds its pages in the Viewer's strip, scrolling between the previous and next posts so both stay one tap away.
- Danbooru is now a search source, with artists available as creators you can follow.
- AIBooru is now available as a search source.
- Danbooru and AIBooru share one "Booru" entry in the source picker, like the R34 sites, so the picker stays compact.
- The search editor warns when Danbooru will only get the first two tags of a Unified search, since guests can search at most two tags there.
- A Danbooru-only search with more tags than Danbooru allows is stopped with an explanation instead of failing at the provider; ranked sorts allow one tag, because the sort uses the other.
- For You learns across Pixiv, Danbooru, AIBooru, Gelbooru and Rule34.xxx: Likes on one source now suggest the same interests on the others, even sources you haven't liked anything on yet.
- Add your own booru in Settings → Sites by typing its address. Theoria checks whether it is a Danbooru or Gelbooru 0.2 site and adds it as a source you can search, like and save from.
- Sites that need an API key ask for one when you add them. Keys stay encrypted on your device and are never included in backups.
- New sites stay out of Unified search and For You until you turn that on for the site.
- Each site can be re-tested, renamed, given new keys, or given its own User-Agent and Referer.
- Removing a site keeps its likes, Codex items and history; they open again when you add the site back.
- A site behind a browser challenge can be verified in the app: pass its check and the page closes by itself once Theoria gets through, and the source works right away.
- Verify in browser tells you when a site still refuses Theoria after its check, instead of failing later.
- A site whose re-test is blocked by a challenge offers Verify in browser on its row.
- Removing a site also removes the browser cookies Theoria held for it.
- Search now has saved searches alongside saved tags. Save the search on screen and run it again with a tap.
- Hold a tag in a post's tag sheet to save or unsave it.
- Like a post from the Viewer's info sheet without closing it.
- Share a post link from an added site to open it in Theoria.
- Importing a Codex with posts from a site you haven't added offers to set that site up.

### Changed

- Unified search shows results as soon as the first sources answer; slower sources add their posts below without moving what is already on screen.
- Reopening the app shows your last search right away while it refreshes.
- Hitomi cards, and Iwara cards with a custom thumbnail, now load small thumbnails instead of full-size images.
- Choosing a page in a Hitomi gallery loads small page thumbnails instead of full pages.
- Feeds start loading the next card images before you reach them when you are on an unmetered network.
- rule34.xxx posts show a lighter sample in the Viewer first, then the original.
- Gelbooru's untagged feed loads several times faster, including every further page.
- The Viewer's page bar now fills up to the current page, like video progress.
- On nhentai, a post's page gallery fills in right away with small previews, and each page sharpens once it stays on screen.
- Collections saved for offline use now stay available in the released app, and copies saved before this update are recovered when the app starts.
- Post cards show their like, count, duration, time and source as plain marks over soft edge shading instead of separate badges, so more of each post stays visible.
- Galleries you have partly viewed show how far you got as a thin line along the bottom of the card.
- Liking a post from a card now gives the same haptic tick, heart pop and pink heart as liking it in the Viewer.
- Recents' All view now groups each day's searches in one row at the top of that day, above the posts you viewed.
- Searches in Recents read like the search editor: "or" alternatives are muted and excluded tags are red, with the source and time beside each search.
- Pixiv tags show their English name beside the Japanese tag on one chip, and tapping it searches the Japanese tag.
- Pixiv tag translations are always shown in English, whatever language your phone uses.
- Feed cards load a source's preview-size images instead of originals, so feeds fill in faster and use less data.
- On a metered network, the Viewer preloads only the next and previous videos, and only their opening seconds, to save mobile data.
- Theoria keeps more already-seen images on your device (up to 512 MB), so scrolling back reloads them without downloading again.
- Saving a post offline reuses the copy already loaded on your device instead of downloading it again, including videos you have watched through.
- Scrolling feeds, liking posts and typing in Search do less redrawing, so they stay smoother on busy screens.
- Video, GIF and animation timelines in the Viewer redraw their progress without rebuilding the controls on every frame.
- The Viewer keeps fewer pages decoded in memory ahead of you and swipes through animated pages with less memory pressure.
- Pixiv animations fetch their frame details once and share them between the card and the Viewer.
- Settings statistics now update only while you're looking at them, instead of in the background.
- The Codex library and its covers open faster on large collections.
- Opening a video in the Viewer stops the feed cards behind it, so they no longer keep downloading while hidden and the Viewer starts playing sooner.
- A clip opened from the feed is kept on your device as it plays, so looping it does not download it again.
- Images already on your device show straight away instead of first checking back with the site, so gallery pages Theoria preloaded appear without a delay.
- The next gallery page is prepared before you turn to it, so it appears immediately.
- Preloading pages further ahead uses less processing and memory.
- Opening a post loads what you tapped first, before preloading the pages and posts around it.
- Opening a video from a feed card starts playing sooner, from what the card had already downloaded instead of fetching it again.
- Swiping to the next video starts from what Theoria preloaded even while that preload is still running.
- The first scrub preview appears sooner when you start dragging a video's timeline.
- Videos next to the one you're watching preload only their opening seconds on every network, so watching one video no longer downloads up to about 48 MB of videos you may never open.
- Seeking a video past what it has loaded, and letting go after scrubbing, resume playback sooner: the abandoned download is dropped at once instead of being read out first.
- Scrub previews appear sooner when you drag a video's timeline, most of all on a second drag, and stop downloading as soon as you let go.
- Letting go after scrubbing a video starts playback on the frame the preview showed, and much sooner when you scrub to a part of the video that hasn't loaded yet.
- Videos in the Viewer start, and resume after a seek, once half a second has loaded instead of a full second. A video that has already had to stop and load waits for the full second again, so a slow connection doesn't stall more often.
- Sites proven to work since you opened the app show a check mark on their row in Settings → Sites and beside Verify in browser, replacing the "Working" text.
- A site's API keys sit behind a collapsed "API key" item on its page, which opens to show their options.
- Invert scroll direction moved into Settings → Controls, the renamed Classic controls sheet, with more room between its options.
- Accounts and Sites are now one Settings → Sites page, listing built-in and added sources with each one's account and browser check.
- Built-in sources behind a browser challenge, like Iwara, can now be verified in the app; tapping a challenged source opens its check.
- Settings pages show their full path in the title, such as Settings / Sites / Safebooru.
- Test all in Settings → Sites checks every source with a real search, naming each one as it goes and marking the result on its row.
- Unified search says when a site is down for maintenance, so you know the results are missing it. Dismiss the notice and it stays away until that outage ends.
- Unified search says when a site needs browser verification, with Verify in browser and Dismiss.
- In Settings → Sites, Test all sits in line with the Built-in header.
- The first search after opening the app starts faster on Wi-Fi: Theoria reconnects to the sites you used last while the app comes up.
- Networks whose IPv6 doesn't really work no longer slow down new connections once Theoria has noticed.
- Source menus show a red dot on sources that are down or need verification.
- The save picker suggests Codices you just saved to from the same search.
- Fullscreen brightness and volume carry over between videos for the rest of your session.
- The creator's name in the Viewer's info sheet is now a link to their page.
- For You uses a sparkle icon, matching For You searches in Recents.

### Fixed

- On networks with broken IPv6, sources no longer stall for up to 30 seconds or fail to connect, and one slow source no longer blanks a whole Unified search.
- Sources no longer all start marked as "can't be found" after a brief network hiccup; a site is only marked missing once separate lookups have failed.
- R34V videos play again in feeds and the Viewer; they previously failed to load on every Android device.
- Videos are requested with the same User-Agent as the site's images, including a custom site's own User-Agent, so sites that check it serve their videos too.
- A R34V or R34G search with excluded tags now shows its results when one post's details can't be read, instead of failing the whole page.
- Switching source in Search now shows that source's last search, so the results and the filter button always match the source you picked.
- Opening an nhentai or Hitomi gallery in the Viewer keeps its cover on screen until the first page loads, instead of flashing to black.
- When a post's full image fails to load in the Viewer, its preview now takes its place instead of spinning indefinitely.
- Typing a tag's English name in Pixiv search and pressing Enter now searches the matching Japanese tag instead of the English text.
- Pixiv searches keep tags that include parentheses, such as ラム(リゼロ), instead of cutting them short.
- Gelbooru and Rule34.xxx tags with apostrophes or ampersands, such as jojo's_bizarre_adventure, now display correctly and find their posts.
- Paheal cards show their images again, with or without tags.
- Rule34Gen cards show their thumbnails when browsing without tags.
- Rule34Gen and Rule34Video searches show every card's thumbnail, not just the first few.
- nhentai pages that stall partway through loading recover in a few seconds instead of hanging for up to half a minute.
- When a site is down, searches fail quickly instead of waiting about a minute.

## [1.3.0] - 2026-11-06

### Added

- Share a provider link to Theoria from any app to open it here.
- Settings > Sources has a shortcut to let provider links open in Theoria directly, and shows which sites are on.
- Search and For You now retry failed feeds on their own when your connection comes back.
- Back up daily to a folder you choose, under Settings > Storage & app. Theoria keeps the last seven and tells you if one fails.
- Backups now include your statistics when you include Recents.
- Undo right after deleting a Codex or clearing Likes.
- Your favorite tags now appear in the search editor's Saved section with a star.
- Tap a saved tag to add it, again to exclude it, and once more to clear it; the chip shows which applies.
- Saved tags matching what you type appear first in the suggestions, marked with a star.
- Tap a tag in the search editor and choose Save tag to add it to your saved tags, or remove it from them if it is already saved.
- Save an "or" group as a saved tag from any of its tags' menu; tapping the saved group adds the whole group to your search, and tapping it again removes it.
- Give a saved "or" group a name when you save it, or later from Manage in the Saved section; the chip shows the name instead of its tags.
- Liking a post in Recents or in the Followed and Searches collections now opens its related posts, as it does in Search, For You and creator pages.
- Hold a post and choose More like this to open its related posts without liking it, in Search, For You, Recents, creator pages and the Followed and Searches collections.

### Changed

- Manage saved tags from the Manage action in the Saved section, which replaces Favorites in the search editor's overflow menu.
- The Favorite tags sheet is now called Saved tags.
- Feeds now say you're offline instead of blaming each source when the connection is the problem.
- On a metered network, feed cards now autoplay a smaller video stream when the source offers one.

### Fixed

- Search Reset is available immediately for restored tags, without needing to edit a tag first.
- Opening a video on a metered network or with Data saver no longer downloads a larger version in advance that the Viewer then doesn't play.
- Restoring a backup now adds what's missing to your existing profiles and collections, and your profiles keep their names. Restoring the same backup again no longer creates duplicates.
- Retrying a search that timed out now repeats that search instead of the one before it.
- For You now shows sources that need an account and opens Source accounts from them, as Search does.

## [1.2.0] - 2026-11-04

### Added

- Sort the Codex Library and the library order in Add to Codex by Most watched or Most opened, using the time and open counts shown in Stats.
- Removing a tag from the search editor offers a brief Undo.
- Post info now shows your search under the tags and can run it from there, so you no longer have to go to Search first.
- Add a post's tag to an "or" group from post info with "+ or"; tags of another type dim while a group is the target.
- Exclude tags and build "or" groups in a Codex's "Search with these tags".
- Filter a Codex's tags while building a search, and switch source in place without an extra menu.

### Changed

- Recents sections (All, Watched, Codex, Searches) moved from a row of chips into a dropdown beside the source selector, leaving more of the screen for your history.
- The search editor now shows your tags as one readable query, in the order you added them, with "or" groups inline and excluded tags below.
- Add an alternative right on its "or" group; the mode and target rows are gone, and the button beside the field shows how the next tag joins.
- Tapping a tag opens its actions right next to it.
- The tag field sits just above the keyboard, and your query stays visible above the suggestions while you type.
- Search is now at the top of the editor, with Favorites, Undo last search, and Reset in its overflow menu.
- Post info tags now wrap with their full names instead of being cut off in columns. Tap a tag to add it, again to exclude it, and once more to clear it.
- Artists, series, and characters now come before general tags in post info, and very long tag groups collapse behind "+N more".
- Tag counts are shortened, such as 84k or 1.2m.
- The Viewer's post info uses a compact action row, so tags start near the top. Go to Search and Open in browser are under More.
- Randomize in a Codex's search is now Draw, which takes up to five tags from one saved post so they are known to appear together.
- A Codex's search now keeps each tag's type, so an artist is searched as an artist.

### Fixed

- Moving to another post or image in the Viewer no longer brings back the header and footer; they stay hidden until you tap.
- Zooming in the Viewer, by pinching or double-tapping, no longer brings back the header and footer.
- The search bar over results now reads "mountain or snow" for an "or" group instead of listing the tags as if both were required.
- When an "or" group's tag type rules out suggestions, the editor now says so instead of showing nothing.
- Adding a typed tag from another source's post now warns you before it switches Search to that source and removes your other typed tags.

## [1.1.0] - 2026-11-03

### Added

- Sort the Codex Library by name, date added, or item count from Reorder mode; switching back to Manual restores your own arrangement.
- Use the Codex Library sort as the non-suggested order in Add to Codex.
- Rename a recommendation profile from its Settings menu, keeping its likes, Codices, and hidden tags.
- Pull down on the Viewer to close it; the media follows your finger, then lands back on its card.
- Swipe up on the Viewer to open post information.
- Hold a video, GIF, or ugoira to play it at 2× until you let go; long press still opens information on other media.
- Liking a post in the Viewer gives a small heart pop and a haptic tick.
- Pull down to refresh Search results and For You.
- Long-press and drag across a Codex in edit mode to select a whole range of posts.
- Tap the current tab again to scroll back to the top.
- Show a Play icon on animated posts in the Viewer's thumbnail strip and recommendation drawer.

### Changed

- With a duration filter on, posts now keep appearing while you scroll, and the next page loads sooner instead of waiting for every duration on the current one.
- With a duration filter on, posts appear in feed order, and a post that takes too long joins the bottom of the list instead of shifting everything above you.
- Duration lookups read far less data per video and run several at a time.
- Pixiv ugoira now show up under a duration filter instead of always being hidden.
- Redesign the full-screen Viewer around the artwork: controls now float on soft shadows instead of solid bars, on images, animated media, and video alike.
- Tint the seek bar and selected thumbnail with a vivid color from the current artwork, such as hair, clothes or background, falling back to white for monochrome art.
- Give the seek bar the full screen width in portrait for finer scrubbing; it thickens and shows a handle while you drag.
- Show sharp scrub previews in the video's real shape, with a large time and how far you have moved, while other controls fade away.
- Show brightness and volume on a readable rail on the side you are swiping, instead of a tiny label at the top.
- Show double-tap seeking with a soft edge shadow and chevrons pointing the way you jumped.
- Double-tap seeking no longer opens the Viewer controls.
- New recommendations now add to the Viewer's recommendation drawer instead of replacing what was there.
- Show the page position of multi-page image posts as a segmented bar above the thumbnails.
- Animated WebP now uses the same progress bar as other media, including the thin line while controls are hidden.
- Show the playback speed beside the time when it is not 1×.
- Posts with video open more smoothly, and video cards take much less work to appear in feeds.
- With controls showing, swipes and taps just above a video's timeline now work, instead of that strip of the screen ignoring them.
- Show every Codex in the Library as a cover tile with its name and count on the cover, matching the Saved collections; Codex actions now open by long press.
- Separate Saved from the other Codices in the Library with a thin line.
- Choose the source in For You and Recents from the same icon menu as Search.
- Mark watched posts in Search and For You with an eye icon instead of a time label that looked like an upload date.
- Opening a creator now slides in quickly and Back plays the exact reverse, replacing a slow crossfade.
- A Codex now grows out of its Library tile and shrinks back into it.
- Reordering Codices and For You sections glides neighbouring rows, settles the dropped row, ticks at each position, and scrolls long lists at their edges.
- Tapping a tab slides to it instead of jumping.
- Slow swipes between the main tabs commit at about 16% of the screen, like the Viewer, instead of snapping back before half.
- Viewer controls fade in and out, and Settings pages and For You views transition instead of cutting.
- System back in the Viewer now follows your swipe, shrinking the media before it returns to its card.
- On video, brightness and volume swipes use the outer columns of the screen, leaving the centre for closing and information.
- Viewer swipes keep your finger's speed when they land, and swiping during a landing continues to the next post instead of being ignored.
- A short, fast flick now changes post, a slow drag needs about 16% of the screen, and flicking back cancels the swipe.
- Video keeps playing while you swipe.
- Pages stretch and tick softly when there is nothing further to swipe to.
- Double-tap zooms at the tapped point with a smooth animation, and pinching now zooms around your fingers.

### Fixed

- Zoomed gallery pages can now pan to their edges when they are a different shape from the first page.
- Browsing many Codices no longer keeps growing memory use.
- Feeds no longer reshuffle into different columns after closing the Viewer or when scrolling back up.
- Gelbooru videos no longer disappear from a duration filter for five minutes when the host is briefly overloaded.
- Searching with a Codex's tags now always updates Search's tags and runs that search, instead of sometimes repeating the previous one when Search had not opened yet.
- Smooth the Viewer's closing animation by waiting to start feed videos until the media lands on its card.
- Remove the navy band behind the status bar above the Viewer's black background.
- Double-tap to zoom a still image anywhere on screen, not only in its middle.
- Keep zoomed media on screen instead of letting it be dragged out of view.
- Return a post to its card in Recents' All view, instead of playing the fallback animation for posts on screen.
- Show the Codex Library immediately when leaving a Codex, instead of a blank screen while it reloads.
- Stop a Codex briefly saying it no longer exists, or that it is empty, while it opens.
- Show a Codex and the Saved screen immediately when returning to them from the Viewer.
- Open the Viewer and Codices without waiting for settings and likes to reload.
- Open Add to Codex with your Codices already listed, instead of briefly empty.
- Stop the whole app redrawing whenever a post opens, which stalled the opening animation.
- Stop feed videos going blank behind the Viewer when you tap a post.
- Open large Codices like Likes with their posts already showing, instead of an empty screen after the opening animation.
- Stop rapid flicks in the Viewer being dropped when one lands while the previous post is still settling.
- Stop the Viewer dipping to black when the full image replaces its preview, on opening a post and while swiping.
- Keep a loading thumbnail or video inside the media's own shape instead of briefly filling the screen.

## [1.0.1] - 2026-11-02

### Fixed

- Refresh storage usage when Settings opens so Storage & caching shows totals before Manage storage is opened.
- Keep Search's scroll position current with the Animated filter enabled, so returning to Search does not jump to an older position.
- Keep Search's saved scroll position aligned when local filters change which posts are visible.
- Wait for the saved post's duration filter decision before restoring Search's scroll position.
- Show a GIF card's thumbnail immediately while the full GIF downloads, instead of leaving the card blank until the download finishes.
- Stop large GIFs from holding up other thumbnails, and stop downloading GIFs that are scrolled past before they are visible.
- Keep GIF cards animating when a static sample is also available, instead of replacing the animation with a still image.
- Let large GIFs finish loading in the Viewer on slow connections instead of restarting after 20 seconds.
- Show a thumbnail instead of the animated GIF on collection covers, so covers load faster.
- Keep the Viewer on the current post when a swipe is abandoned, instead of bouncing to the previous post and getting stuck on its thumbnail.

## [1.0.0] - 2026-11-02

### Fixed

- Keep committed search input cleared when autocomplete finishes late.

- Restore the previous For You sort when Undo is tapped before a filter reset finishes loading.

- Keep Recents days distinct across years.
- Clear the Auto-save alternative target when removing a tag group to avoid editing the wrong rule.

- Restore language and Full color filters when undoing Clear filters.
- Exclude retained download history from storage usage totals and label it separately.

### Changed

- Start loading fullscreen swipe destinations and buffering their media during the drag, showing thumbnails and waiting until the transition settles to play.

- Keep up to 400 days of local activity history for Stats trends while preserving existing lifetime totals.
- Keep private thumbnails for posts in Codex statistics top lists, even after cache clearing or removing a like.

- Choose Codex actions from a labeled, grouped menu, with automatic tag rules moved into their own Auto-save sheet that shows source icons and reveals the tag list only while adding a tag.
- Choose post actions from the same labeled long-press menu, led by saving, with search terms moved into their own sheet and Remove from Codex set apart at the end.
- Search from a one-line bar that opens a full-screen editor showing every tag, grouped by type on sources like Hitomi, with Must have, Any of, and Without always on screen.
- Tap any search tag to choose what happens to it, instead of excluded tags being removed immediately.
- Use labeled menus for viewer Info, download actions, and the Codex search source picker, and remove redundant Cancel and Done buttons from related sheets.
- See active filters on a filter button that names them, shows their number when there are more than two or while scrolling, and clears them in one tap with Undo.
- Use one filter sheet layout across Search, For You, Codices, and creators. Search filters now apply together when the sheet closes.
- Filter Search by more date ranges, including custom dates, on every source using each post's date.
- Open Likes, Followed, and Searches directly from their own covers in the Codex library, with See all and actions visible on the Saved screen.
- Reach any For You interest from jump chips under a larger Your mix shelf, with each shelf's Pin, Save to Codex, and Dismiss in its own menu, and New search and Reorder in the header menu.
- Open Recents on a day-by-day timeline of posts and searches, with evenly sized post shelves, For You searches filtered inside Searches, a visible pin button, and clear actions that name what they clear.
- Say Save and Saved instead of Pin across Recents and For You, with a bookmark icon.
- Rerun a saved search in one tap from the Saved row in the search editor.
- Hold Likes, Followed, or Searches in the Codex library to open their menus, as on the Saved screen.
- Read your whole setup at a glance on a redesigned Settings screen, where each row shows its current value and opens a sheet or page.
- See Stats on their own screen, with time split by activity, 7-day, 30-day, and yearly trends, jump chips, and a ranked list of Codices with their top posts.

### Removed

- Remove the minimum score filter. Older saved searches keep working and ignore any score they stored.

### Fixed

- Android Back buttons and gestures now play the Codex exit animation, including Saved Sub-Codices.

- Slide Codex screens from left to right when going back, with the previous screen entering from the left.
- Try another available video decoder when the preferred decoder cannot start, allowing feed previews and fullscreen playback to recover from hardware decoder resource exhaustion.

## [0.12.0] - 2026-11-01

### Changed

- Read a prominent Highlights summary first in each release, with detailed changes available under “Full details” and larger, bold section headings with separators.

- Keep For You row actions collapsed behind a chevron until opened.

- Show person-plus and person-check icons for artist follow actions.

- Dismiss For You rows and undo dismissal without refreshing the other searches or their posts.
- Center the For You source selector in the overview header and remove redundant source labels above search rows.
- Re-seed the first For You feed when refreshing the overview.

- Skim the in-app changelog with collapsible, highlight-colored version titles; older versions start collapsed.

- Gelbooru’s Animated filter now matches any of animated, animation, video, gif, or animated_gif.

### Added

- Reorder For You searches with the same drag handles and accessible move controls as Codex.
- Create an additional personalized search at the bottom of For You with New search.
- Move a For You search into Saved Searches with Save to Codex, removing its row only after saving succeeds.

- Browse personalized interest sections and an exploration section in For You, with previews that open the full feed or Viewer.
- Pin For You sections in Saved Searches, dismiss unwanted interests, and shuffle suggestions while keeping pins.
- Find more focused For You sections through co-occurring liked tags, provider tag counts, and the smart Codex tag-matching lookup.

- Open a collapsible “More like this” thumbnail stripe after liking in fullscreen, and jump to related posts without leaving the viewer.
- Like posts directly from Searches and Followed feeds, including their previews in Saved.
- Collapse Search into a compact strip attached to the top-right corner, with a rounded left edge and closer search and source buttons; restore the previous layout with Legacy “Old Search Bar”.
- Use Legacy Instant Seek to seek continuously while dragging instead of previewing timeline thumbnails.
- Jump between fullscreen posts with a centered seven-thumbnail strip below the seek bar, with evenly spaced thumbnails and matching screen-edge gaps.
- Swipe up or down on the left or right of fullscreen videos to adjust brightness or media volume, with a compact level indicator at the top of the video.
- Browse Likes, Followed, and Saved Searches together from the new Saved overview.
- Combine selected Saved Searches into a live feed, with independent loading and Retry for each query.
- Use Search Undo to revisit previous queries and source selections in the current session.
- Clean a Codex by removing posts already present in selected collections, with Retry and Undo.
- View browsing time, watching time, post opens, and top posts for individual Codices in Settings.
- Browse downloads in a thumbnail grid.
- Open saved files from download history.
- Remove entries from download history.
- Delete downloaded files individually or in bulk.
- Filter Recents by source.
- Preview timeline thumbnails while scrubbing videos and animations, then seek when you release.
- Automatically enter picture-in-picture when leaving Viewer during video playback.

### Changed

- Show Search’s “Continue loading” control at the bottom of the results grid.

- Move the Recents source dropdown into the header, replacing the Saved searches shortcut now available in its own subcodex.
- Use the same trash icon as For You for clearing Recents.

- Show brightness and volume indicators at half their previous size, just inside the top of the video.
- Find fullscreen downloads in the post’s long-press menu.
- Scroll the fullscreen thumbnail strip through the full post list, loading more posts as you reach the end.
- Find Invert scroll direction in the new Preferences category.
- Preserve the feed card’s rounded corners and crop while expanding media into fullscreen and returning it to the grid.
- Show Codex post counts in cover badges, with compact titles and aligned overflow menus.
- Give Saved a full-width library card with a larger title and separate, tappable Likes, Followed, and Searches counts.
- Expand Search controls when changing sources.
- Dismiss fullscreen media with a quick downward slide when its feed card is unavailable.
- Keep playback settings open while adjusting options; close them on an outside tap or after five seconds without interaction.
- Make fullscreen posts and gallery media follow your finger while swiping, including when cancelling a swipe.
- Keep the app responsive while preparing large Codices for fullscreen viewing.
- Focus support on Android 16 and Android 17; new builds require Android 16 or newer.
- Use Android’s configured interaction sounds for Compose controls.
- Hide post titles in Saved sub-Codex rows for compact, evenly sized previews.
- Open artist profiles from nhentai posts to browse their galleries.
- Match post source badges to the height of the last watched timestamp.
- Keep “More like this” previews consistently sized so tall posts do not dominate the row.
- Use consistently sized previews in Saved sub-Codex rows.
- Show watched progress and the last watched time on Search and For You results, matching Recents.
- Keep post previews on the last media viewed when returning from fullscreen, including in Recents.
- Resume multi-media posts at the last viewed item when opening them from Search, For You, or Recents, including when swiping between fullscreen posts.
- Use a monochrome launcher icon for non-production builds so they are easier to distinguish from the production app.
- Animate swipes between fullscreen posts and gallery media.
- Expand tapped post media from its feed card into fullscreen.
- Shrink fullscreen media back into its feed card on close, bringing the current post near the center first.
- Simplify Search source selection with centered icons in separate rounded chips, a compact R34 submenu, and highlights for sources included in Unified.
- Show the destination Codex’s name in post save confirmations.
- Keep Saved sub-Codex feeds loaded for the session when reopening them.
- Shorten the Saved Searches title to “Searches”.
- Show a right arrow beside each Saved sub-Codex title to make opening it clearer.
- Resume videos where you left them when revisiting up to five nearby Viewer posts in either direction, until you exit Viewer.
- Keep the last seek thumbnail visible beneath the spinner while the next frame loads.
- Label the Codex tab header “Codex Library”.
- Hold a Codex title or Saved section name to open its actions or management sheet.
- Reduce vertical spacing around the For You source dropdown.
- Reduce vertical spacing around the Search toolbar.
- Search collections in Save to Codex.
- Show a green highlight and checkmark for Codices that already contain the post in Save to Codex.
- Preload Save to Codex tag matching when opening a post’s hold menu to reduce waiting in the save picker.
- Prioritize Save to Codex destinations relevant to the applied search and incoming post tags, with an option to return to library order.
- Activate Unified Search by holding sources, with the current single source hidden from the picker.
- Adjust selected Unified sources’ weights in 5% steps, with other weights updating immediately while the chosen weight stays fixed.
- Collapse Unified Mode settings when browsing a single source.
- Automatically reapply Search when returning after changing its Unified weights.
- Remember Viewer play mode.
- Adjust playback speed with a slider.
- Show a thin playback progress bar while fullscreen controls are hidden.
- Use black media backgrounds.
- Hide the gallery counter for single-media posts.
- Show cached Viewer previews sooner.
- Show the first Pixiv Ugoira frame sooner.
- Reduce lag when opening or switching animated posts.
- See storage usage in a chart with a category breakdown.
- Use more compact collection actions, with matching toolbar icons for Clean Codex and Make available offline.
- Use more compact filter controls.
- Use more compact applied-search summaries.
- Improve accessibility labels for tag actions.
- Improve touch targets for tag actions.
- Make the post hold menu more compact with half-height include/exclude buttons.
- Remove repeated type labels from tag names in the post hold menu.

### Fixed

- Preserve the For You feed position and related-post shelf after closing fullscreen, and defer hidden overview previews while replaying a search.

- Prevent shuffled For You interests and Explore from failing with a comparison-contract error.

- Restore thumbnails for downloaded videos and exported animations after reopening the app, using the saved files.

- Smooth the grid’s movement when collapsing the search bar by animating the remaining toolbar gap.
- Wait until fullscreen finishes closing before Hide liked, Hide saved, and Hide watched remove its posts from the feed.
- Keep fullscreen recommendations out of the bottom strip and preserve the original feed order, returning to its next post after the last recommendation.
- Apply the app’s dark sheet theme to Followed Authors, matching Saved Searches.
- Look beyond already-visible Pixiv recommendations before reporting “No new results”.
- Reduce timing-related video playback failures.
- Include navigation fixes for predictive-back races and transition clipping.
- Return fullscreen Saved previews to their sub-Codex cards, scrolling the carousel to the exited post.
- Show tag post counts supplied by nhentai and retain completed counts when further lookups time out.
- Return fullscreen “More like this” posts to their shelf cards, including after swiping to an offscreen related post.
- Keep liked posts visible until their “More like this” recommendations are dismissed, including with Hide watched, Hide liked, and Hide saved enabled or when liking from fullscreen.
- Resume autoplaying feed videos at the position where you left fullscreen playback.
- Open nhentai page links at the linked gallery page, including when pages load after the cover.
- Close Codex when using Go to Search, including from its Viewer.
- Make Viewer error Retry buttons respond to taps.
- Clear stale Viewer errors when video playback succeeds, and keep post-resolution timeouts from interrupting loaded media.
- Extend the landscape navigation sidebar background to the bottom of the screen.
- Automatically retry a video once after a decoder or rendering failure, keeping your playback position.
- Restore the previous search’s scroll position when using Search Undo.
- Keep the background around the notification bar black in landscape.
- Dismiss the keyboard when swiping between tabs or leaving Search input.
- Collapse expanded Search controls when scrolling results, while preserving pending edits.
- Restore saved Search positions through loading and pagination.
- Reset Search to the top after Apply.
- Preserve Library scroll when returning from a collection.
- Keep videos, GIFs, and Pixiv animations playing while dragging the seek bar without resuming paused playback.
- Prevent forward swipes from skipping unresolved galleries.
- Show restoration progress only during actual session recovery.
- Preserve related-post shelf navigation after liking from fullscreen.
- Keep previous pages reachable after empty results.
- Show related posts after liking creator uploads.
- Show nhentai’s “More like this” recommendations after liking a post.
- Refresh Followed covers from the first available post in the selected feed order.
- Preserve provider tag counts.
- Show counts for typed terms in the tag hold menu.
- Rank suggestions using available counts.
- Keep tag-sheet selections consistent with the Search draft when switching between included and excluded terms.
- Remember Unified source weights for each enabled-source combination.
- Use the artist as the nhentai author.
- Remove annotations in parentheses, square brackets, and curly braces from nhentai titles.
- Preserve For You history when clearing ordinary searches.
- Count only successful searches in lifetime statistics.
- Keep successful provider results visible when another source fails during pagination.
- Improve download recovery after app restarts, including interrupted animation exports, without duplicating uncertain transfers.
- Improve offline-save recovery after app restarts, including newly queued offline posts.
- Make profile deletion recoverable after interruption.
- Retain Like changes across navigation with Retry feedback when needed.
- Retain preference changes across navigation with Retry feedback when needed.
- Keep Automatic Codex tags in a compact scrollable list.
