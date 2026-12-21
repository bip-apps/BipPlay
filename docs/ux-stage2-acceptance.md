# Bip Experience 2.0 — Stage 2 acceptance (Android TV)

Development candidate. Test with physical D-pad/OK/Back on adult and child profiles.

- [ ] For You, Following, Search and Library: open a video well down/across a shelf. Return; focus and scroll should return to that same card if it is still present.
- [ ] Play a related video, then return; restoration targets the original browsing card.
- [ ] Remove/filter that card on a test profile while playback is open; return to the selected menu fallback, never restore a different or excluded video as the target. Asynchronous shelf loading can also require the fallback.
- [ ] Switch profiles, use Guest, and use a parent-locked child profile; no restoration target from another profile or section, and no bypass of existing content policy.
- [ ] Try remote/cast playback and resume; normal navigation and playback unchanged.
- [ ] Check remote focus ring after restoration and rapid Back/menu actions; no stuck or unexpected focus. Confirm menu selection and Search continue to work.

The return target is memory-only. It is not a playback/history change or persistent history. Physical navigation testing and the Android build are release prerequisites.
