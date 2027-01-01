- Make the image of each check that has tools in the run worker, and run the check there. It is saved in the selected image registry, or
  loaded into the Docker daemon when there is none. Without its image a check does not run, and the result is not verified
  (`check_image_unavailable`). A run worker of an older version refuses such a check. The catalog has no tools yet, so no check uses this now.
