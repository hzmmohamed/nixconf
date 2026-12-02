# Microsoft Graph /sites?search=* values (slurped) -> [{id, name, web_url}],
# your OneDrive first, then sites by name.
[{id: "onedrive", name: "Your OneDrive", web_url: null}]
+ (map({id, name: .displayName, web_url: .webUrl}) | sort_by(.name | ascii_downcase))
