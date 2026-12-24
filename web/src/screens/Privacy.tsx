// Row 30 (I1): "What Earshot stores about you". One plain page, written as Serena, linked from the sign-in
// page, the web player's Account page and the phone's Settings > About (PRIVACY_URL). It opens without
// signing in, at #privacy. The Podcast Index terms (v1.1, section 3.4) require a privacy policy that says
// what is collected and how it is used and shared.
//
// Keep it true: when a table, an outside service or a setting changes, change this page in the same PR.
// The facts were checked against supabase/migrations 001-020 and supabase/functions as of row 30.

export const PRIVACY_URL = "https://jpollack40.github.io/earshot/#privacy";
export const PRIVACY_UPDATED = "20 December 2026";

export function PrivacyPage({ onBack }: { onBack?: () => void }) {
  return (
    <div className="page privacy">
      <header className="bar">
        {onBack && (
          <button className="icon" title="Back" onClick={onBack}>
            ←
          </button>
        )}
        <h1>What Earshot stores about you</h1>
      </header>
      <article className="privacy-body">
        <p>
          Earshot is a podcast player I built for myself and a few friends. There are no ads, no analytics and no tracking, and
          nothing is ever sold. This page says plainly what is kept, where it is kept, and who can see it.
        </p>
        <p className="muted small">Serena · last updated {PRIVACY_UPDATED}</p>

        <h2>The short version</h2>
        <ul>
          <li>Your account holds your podcasts, where you are in each episode, your listening history, bookmarks, playlists and settings, so your phone and the web player stay in step.</li>
          <li>
            <strong>I can read all of it.</strong> I own the database, so everything in your account is visible to me. I don't go looking, but you should
            know that I can.
          </li>
          <li>A few outside services do part of the work (search, transcripts, AI, notifications, hosting). Each one is listed below with what it sees.</li>
          <li>You can export your data, change your password, or delete your account and everything in it at any time.</li>
        </ul>

        <h2>What your account holds</h2>
        <p>On the Earshot server (a Supabase database), for each account:</p>
        <ul>
          <li>
            <strong>Sign-in:</strong> your email address, your password (stored scrambled by Supabase, so nobody can read it back, not even me), when the
            account was made and when you last signed in. I set your first password when I made the account, so please change it (see below). If you
            forget it, ask me: I'll set a temporary one for you to change. There are no reset emails.
          </li>
          <li>
            <strong>Your library:</strong> the podcasts you follow and pin, and your settings for each show (speed, Smart Speed, Voice Boost, skip lengths,
            new-episode rules and keywords).
          </li>
          <li>
            <strong>Episodes:</strong> which episodes are in your queue and New Episodes, which you've played, and where you stopped in each.
          </li>
          <li>
            <strong>Listening history:</strong> every stretch of listening: when, which episode, how long, at what speed, and whether it was on the phone, in
            the car or on the web. That's enough to show a daily routine, so it's worth knowing it's there. It powers the Stats page.
          </li>
          <li>
            <strong>Your notes:</strong> bookmarks (with their notes and titles, and an audiobook bookmark's text) and playlists.
          </li>
          <li>
            <strong>Your audiobooks:</strong> how far you are in each file, under a code made from the file's name and size. The files stay on your phone.
          </li>
          <li>
            <strong>Transcripts and AI results</strong> you asked for: transcripts, summaries, chapters and found ads.
          </li>
          <li>
            <strong>Transcript extras:</strong> the names you gave a transcript's speakers, and each show's "Names and terms" list and word fixes (the list
            is also sent to Deepgram with that show's transcripts, to spell names right).
          </li>
          <li>
            <strong>Stars and snoozes:</strong> which episodes you starred, and which you snoozed and until when.
          </li>
          <li>
            <strong>Friends and alerts</strong> (only if you turn them on): the name friends see and your opt-ins; episodes and moments you sent or were
            sent, with their notes, and whether they were opened (and, if the friend allowed it, finished). Each send is readable only by its sender and
            recipient; a link only by signed-in Earshot accounts that have it. Also your topic alerts (saved transcript searches) with where they matched
            in your transcripts, and the host or guest names you follow with their new episodes found for you.
          </li>
          <li>
            <strong>Browse choices:</strong> your country, favourite categories, hidden shows, and whether you joined "Popular with your friends". That list
            only shows a show when at least two other people who joined listen to it, and never says who. But if only three people have joined, each of
            you can work out what the other two listen to.
          </li>
          <li>
            <strong>Now playing:</strong> what you're playing right now and on which device, so you can carry on from the phone to the web and back.
          </li>
          <li>
            <strong>Your devices:</strong> each phone's model, Android version and Earshot version, and when it last synced. I see these in the owner console,
            to know who needs an update.
          </li>
          <li>
            <strong>Notifications:</strong> a token from Google's Firebase for each phone, so the server can tell it about new episodes.
          </li>
          <li>
            <strong>Problem reports:</strong> sent by themselves when the app crashes or freezes, and when you tap Report a problem (you see that one
            before it goes). A report has the phone model, the Earshot version, the app's recent log, which can include the titles of shows and episodes
            you played, and your note if you wrote one. They go only to me, never to Google or anyone else.
          </li>
        </ul>
        <p>
          One thing is shared and belongs to nobody: when anyone transcribes an episode, one copy of that public episode's transcript is kept for everyone
          who has it, without any link to who made it.
        </p>
        <p>
          Supabase also keeps short-lived technical logs of requests to run the service, which include your IP address. Once a week the whole database is
          copied into an encrypted backup file that only I can open, kept on GitHub for 90 days.
        </p>

        <h2>What stays on your phone or browser</h2>
        <ul>
          <li>
            The phone app keeps its own copy of your library, episodes, downloads, transcripts, bookmarks, playlists, listening history and settings, so it
            works without a connection. It keeps your email and a sign-in token, never your password.
          </li>
          <li>
            Kept only on the phone, never uploaded: the jump record behind "Where was I?" (each skip and seek, kept 90 days) and the activity log of
            what Earshot did by itself (90 days).
          </li>
          <li>Android's own backup to your Google account copies only Earshot's settings, nothing else. A "Back up everything" file goes wherever you save it.</li>
          <li>The web player keeps a sign-in token and a few display choices in your browser.</li>
        </ul>

        <h2>Outside services and what they see</h2>
        <ul>
          <li>
            <strong>Supabase</strong> hosts the Earshot server: the database above, sign-in, and the small server programs that talk to the services below.
          </li>
          <li>
            <strong>Podcast Index</strong> (podcast search and Browse): when you search or open Browse, the server sends your search words, or the names of
            shows you listen to most, to Podcast Index. It also asks Podcast Index about new episodes for every show anyone follows. The requests come from
            the server, so Podcast Index never gets your name, email or account.
          </li>
          <li>
            <strong>LibriVox</strong> (Free books, on the phone): your search words go to LibriVox straight from the phone, so it sees your phone's IP
            address. A book you open is read from LibriVox and the Internet Archive, like any podcast.
          </li>
          <li>
            <strong>Apple</strong>: search on the phone asks Apple's podcast directory directly, so Apple sees your search words and your phone's IP address.
            Browse also uses Apple's public podcast charts, through the server.
          </li>
          <li>
            <strong>Podcast hosts</strong>: like every podcast app, your phone and browser download episodes straight from each show's host, so the host (and
            any ad service it uses) sees your IP address. The phone also fetches feeds directly; the web player fetches them through the server.
          </li>
          <li>
            <strong>Deepgram</strong> (transcripts and article voices): when a transcript is made, the server sends Deepgram the episode's public audio address, and Deepgram
            fetches the audio and sends back the text, along with that show's "Names and terms" list. Nothing about you is sent. Deepgram keeps audio and
            transcripts to improve its own models unless the request opts out (its <code>mip_opt_out=true</code> setting); Earshot sends that opt-out with
            every request. Audiobooks are files on your phone, so when you bookmark a moment in one, the phone sends the 15 seconds either side of it (or
            the stretch you set, up to 3 minutes) through the server to Deepgram. The server doesn't store that audio; the text is kept with your bookmark.
            When you pick audiobook chapters to transcribe, the phone sends the sound of those chapters the same way (with the book's "Names and terms" if
            you set any). The server stores neither the audio nor the text: a book's transcript stays on your phone.
            If you pick a Deepgram voice for articles on the phone, the text of each web article you share to Earshot goes through the server to Deepgram to
            be read aloud, with the same opt-out. The server stores neither the text nor the sound.
          </li>
          <li>
            <strong>Google Gemini</strong> (the AI features): summaries, chapters, Find ads, Find mentions, Muted topics, Highlights, Ask about this episode, bookmark titles and Browse suggestions
            send Gemini the transcript text, your question, your list of muted topics, the bookmarked passage (for an audiobook, with the book's title), the text of the audiobook chapters you ask about, or the names of your favourite shows. Earshot uses Gemini's free tier.
            Under its terms, Google may use what is sent to improve its products, and{" "}
            <strong>Google's human reviewers may read it</strong>, so please don't type anything private into Ask. Google's terms also don't allow the free
            tier for people in the European Economic Area, Switzerland or the UK. If you live there, tell me before you use the AI features.
          </li>
          <li>
            <strong>Google Firebase</strong> (notifications): new-episode notifications go through Firebase Cloud Messaging, so Google sees your phone's
            notification token and the notification text (show and episode titles). When the web player takes over playback, a contentless "check
            now" message reaches your phone the same way.
          </li>
          <li>
            <strong>GitHub</strong>: the web player is hosted on GitHub Pages, and app updates come from GitHub, so GitHub sees your IP address and browser
            when you open the web player or the phone checks for an update. The encrypted weekly backup is kept there too.
          </li>
        </ul>

        <h2>Your choices</h2>
        <ul>
          <li>
            <strong>Export:</strong> download your subscriptions (an OPML file any podcast app can import) and your listening history (a CSV file for any
            spreadsheet). On the phone: Settings &gt; Sync. On the web: Account.
          </li>
          <li>
            <strong>Change your password:</strong> Settings &gt; Sync on the phone, or Account on the web.
          </li>
          <li>
            <strong>Delete your account:</strong> same places. It removes your account and everything listed under "What your account holds" from the server
            straight away, and it can't be undone. The weekly backups still hold a copy until they age out, at most 90 days later, and copies Deepgram or
            Google already kept aren't affected. Your phone keeps its own library unless you also choose "Also clear this phone". You can also just ask me
            and I'll do it.
          </li>
        </ul>

        <h2>Questions</h2>
        <p>Ask me any time. If something here is wrong or unclear, tell me and I'll fix the page.</p>
      </article>
    </div>
  );
}
