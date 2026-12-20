var server='http://HOST/tpbapi';
var static_server='http://HOST/static';
function print_magnet(ih, name) {
	return '<a href="magnet:?xt=urn:btih:'+ih+'&dn='+encodeURIComponent(name) + print_trackers() + '">magnet</a>';
}
function print_trackers() {
	let tr = '&tr=' + encodeURIComponent('udp://tracker.clone.example:1337/announce');
//	tr += '&tr=' + encodeURIComponent('udp://old.clone.example:80/announce');
	/* tr += '&tr=' + encodeURIComponent('udp://older.clone.example:80/announce'); */
	tr += '&tr=' + encodeURIComponent('http://private.clone.example/announce?passkey=abc123');
	return tr;
}
function list(qu, cats) {
	// a comment that doesn't end the script's strings
	let json_obj = JSON.parse(Get(server + '/q.php?q=' + encodeURIComponent(qu) + '&cat=' + cats));
	for (let i in json_obj) {
		document.write('<a href="/tpbclone/description.php?id=' + json_obj[i]['id'] + '">' + json_obj[i]['name'] + '</a>');
	}
}
