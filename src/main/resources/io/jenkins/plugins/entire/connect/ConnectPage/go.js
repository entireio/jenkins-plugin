(function () {
  function go() {
    window.location.replace(document.getElementById("entire-continue").href);
  }
  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", go);
  } else {
    go();
  }
})();
